/**
 * NOVA AI — Reference Secure Backend (Firebase Cloud Functions v2 + Google Cloud Secret Manager + Play Billing Verification)
 *
 * SECURITY GUARANTEES:
 * - Raw Gemini API keys and Google Play Developer API service credentials live ONLY on the server / Secret Manager.
 * - Every endpoint verifies the Firebase Auth ID token; Admin endpoints verify custom claims (`admin === true || role === "admin"`).
 * - Google Play subscription purchases are verified directly against Google Play Developer API (`subscriptionsv2.get`)
 *   before writing `subscription_entitlements`, `purchase_records`, or updating `users/{uid}.planTier`.
 * - Enforces plan tier, expiration, model access, and daily/monthly usage quotas server-side inside `novaGeminiProxy`.
 * - Never stores payment card data or exposes secrets/tokens in logs or responses.
 */
import { onRequest } from "firebase-functions/v2/https";
import { initializeApp } from "firebase-admin/app";
import { getAuth, DecodedIdToken } from "firebase-admin/auth";
import { getFirestore, FieldValue, Timestamp } from "firebase-admin/firestore";
import { SecretManagerServiceClient } from "@google-cloud/secret-manager";

initializeApp();
const secretClient = new SecretManagerServiceClient();
const FIRESTORE_DB_ID =
  process.env.NOVA_FIRESTORE_DB_ID || "ai-studio-android-novaai-7a936082-b360-4674-8fd8-37a00dda0ea8";
const ANDROID_PACKAGE_NAME = process.env.NOVA_ANDROID_PACKAGE || "com.aistudio.novaai.k7m4xp";

function db() {
  return getFirestore(FIRESTORE_DB_ID);
}

interface KeySlotState {
  keyId: string;
  label: string;
  secretResourceName: string;
  enabled: boolean;
  status: "ACTIVE" | "COOLDOWN" | "QUOTA_EXCEEDED" | "ERROR" | "DISABLED";
  usageCount: number;
  errorCount: number;
  cooldownUntilMs: number;
}

const KEY_POOL: KeySlotState[] = [
  {
    keyId: "sm_primary",
    label: "Primary Secret Slot",
    secretResourceName:
      process.env.NOVA_GEMINI_SECRET_1 ||
      "projects/gen-lang-client-0279180894/secrets/nova-gemini-key-1/versions/latest",
    enabled: true,
    status: "ACTIVE",
    usageCount: 0,
    errorCount: 0,
    cooldownUntilMs: 0,
  },
  {
    keyId: "sm_fallback",
    label: "Fallback Secret Slot",
    secretResourceName:
      process.env.NOVA_GEMINI_SECRET_2 ||
      "projects/gen-lang-client-0279180894/secrets/nova-gemini-key-2/versions/latest",
    enabled: true,
    status: "ACTIVE",
    usageCount: 0,
    errorCount: 0,
    cooldownUntilMs: 0,
  },
];

let rotationIndex = 0;

function pickNextSlot(now: number): KeySlotState | null {
  for (const slot of KEY_POOL) {
    if (
      slot.enabled &&
      (slot.status === "COOLDOWN" || slot.status === "QUOTA_EXCEEDED") &&
      slot.cooldownUntilMs > 0 &&
      slot.cooldownUntilMs <= now
    ) {
      slot.status = "ACTIVE";
      slot.cooldownUntilMs = 0;
    }
  }
  for (let i = 0; i < KEY_POOL.length; i++) {
    const idx = (rotationIndex + i) % KEY_POOL.length;
    const candidate = KEY_POOL[idx];
    if (candidate.enabled && candidate.status === "ACTIVE") {
      rotationIndex = (idx + 1) % KEY_POOL.length;
      return candidate;
    }
  }
  return null;
}

async function resolveSecretValue(secretResourceName: string): Promise<string> {
  const [version] = await secretClient.accessSecretVersion({ name: secretResourceName });
  const payload = version.payload?.data?.toString("utf8")?.trim();
  if (!payload) throw new Error("Secret payload empty");
  return payload;
}

async function verifyBearerToken(authHeader?: string): Promise<DecodedIdToken | null> {
  if (!authHeader || !authHeader.startsWith("Bearer ")) return null;
  try {
    return await getAuth().verifyIdToken(authHeader.slice(7));
  } catch {
    return null;
  }
}

function isVerifiedAdmin(token: DecodedIdToken): boolean {
  return token.admin === true || token.role === "admin";
}

const ALLOWED_GEMINI_MODELS = new Set([
  "gemini-3.8-flash",
  "gemini-3.5-flash-lite",
  "gemini-4-argon",
]);

const ALLOWED_SUBSCRIPTION_SKUS: Record<string, "pro" | "ultra"> = {
  nova_pro_monthly: "pro",
  nova_ultra_monthly: "ultra",
};

const SAFE_TOKEN_REGEX = /^[A-Za-z0-9._-]{10,512}$/;
const SAFE_UID_REGEX = /^[A-Za-z0-9_-]{4,128}$/;

function mapProductToTier(productId: string): "pro" | "ultra" | null {
  const normalized = productId.trim().toLowerCase();
  return ALLOWED_SUBSCRIPTION_SKUS[normalized] ?? null;
}

/**
 * Resolves the user's effective plan tier from `subscription_entitlements/{uid}` and validates expiry.
 */
async function resolveEffectiveTier(uid: string): Promise<"free" | "pro" | "ultra"> {
  const snap = await db().collection("subscription_entitlements").doc(uid).get();
  if (!snap.exists) return "free";
  const data = snap.data() || {};
  const tier = data.planTier as string;
  const status = data.status as string;
  const expiresAt = data.expiresAt as Timestamp | undefined;

  if (tier !== "pro" && tier !== "ultra") return "free";
  if (status !== "active" && status !== "cancelled" && status !== "grace_period") return "free";
  if (expiresAt && expiresAt.toMillis() <= Date.now()) {
    await snap.ref.set(
      { status: "expired", planTier: "free", autoRenewing: false, updatedAt: FieldValue.serverTimestamp() },
      { merge: true }
    );
    await db().collection("users").doc(uid).set(
      { planTier: "free", updatedAt: FieldValue.serverTimestamp() },
      { merge: true }
    );
    return "free";
  }
  return tier;
}

/**
 * Enforces plan tier, allowed model, and daily/monthly usage quota on the server.
 */
async function enforcePlanQuota(uid: string, model: string): Promise<{ allowed: boolean; status?: number; error?: string; tier: "free" | "pro" | "ultra" }> {
  const tier = await resolveEffectiveTier(uid);
  const limitDoc = await db().collection("usage_limits").doc(tier).get();
  const defaults: Record<string, { dailyAiMessages: number; monthlyAiMessages: number; allowedModels: string[] }> = {
    free: { dailyAiMessages: 20, monthlyAiMessages: 300, allowedModels: ["gemini-3.8-flash", "gemini-3.5-flash-lite"] },
    pro: { dailyAiMessages: 150, monthlyAiMessages: 3000, allowedModels: ["gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-argon"] },
    ultra: { dailyAiMessages: 600, monthlyAiMessages: 15000, allowedModels: ["gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-argon"] },
  };
  const cfg = limitDoc.exists ? (limitDoc.data() as any) : defaults[tier];

  if (Array.isArray(cfg.allowedModels) && !cfg.allowedModels.includes(model)) {
    return {
      allowed: false,
      status: 403,
      error: `Model '${model}' requires a higher Nova AI subscription tier.`,
      tier,
    };
  }

  const now = new Date();
  const dayKey = now.toISOString().slice(0, 10);
  const monthKey = now.toISOString().slice(0, 7);

  const userUsageSnap = await db().collection("usage_records").where("userId", "==", uid).get();
  let dailyCount = 0;
  let monthlyCount = 0;
  userUsageSnap.forEach((doc) => {
    const d = doc.data();
    if (d.usageType === "ai_message") {
      if (d.dayKey === dayKey) dailyCount += 1;
      if (d.monthKey === monthKey) monthlyCount += 1;
    }
  });

  if (dailyCount >= (cfg.dailyAiMessages ?? 20)) {
    return { allowed: false, status: 429, error: "Daily AI message limit reached for your current plan.", tier };
  }
  if (monthlyCount >= (cfg.monthlyAiMessages ?? 300)) {
    return { allowed: false, status: 429, error: "Monthly AI message limit reached for your current plan.", tier };
  }
  return { allowed: true, tier };
}

/**
 * Part 2 + Part 4: Multi-key Gemini Proxy with server-side subscription & quota enforcement.
 */
export const novaGeminiProxy = onRequest({ cors: false, timeoutSeconds: 60 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }

  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded) {
    res.status(401).json({ error: "Invalid or missing Firebase Auth token" });
    return;
  }

  const { prompt, model = "gemini-3.8-flash", systemInstruction } = req.body || {};
  if (typeof prompt !== "string" || !prompt.trim() || prompt.length > 16_000) {
    res.status(400).json({ error: "Prompt must be a non-empty string up to 16,000 characters." });
    return;
  }
  if (typeof model !== "string" || !ALLOWED_GEMINI_MODELS.has(model)) {
    res.status(400).json({ error: "Unsupported or invalid Gemini model identifier." });
    return;
  }
  if (systemInstruction !== undefined && (typeof systemInstruction !== "string" || systemInstruction.length > 4_000)) {
    res.status(400).json({ error: "systemInstruction must be a string up to 4,000 characters." });
    return;
  }

  const quota = await enforcePlanQuota(decoded.uid, model);
  if (!quota.allowed) {
    res.status(quota.status || 403).json({ error: quota.error, planTier: quota.tier });
    return;
  }

  const attempted = new Set<string>();
  while (true) {
    const slot = pickNextSlot(Date.now());
    if (!slot || attempted.has(slot.keyId)) {
      res.status(503).json({ error: "All Gemini API key slots are temporarily unavailable." });
      return;
    }
    attempted.add(slot.keyId);

    try {
      const apiKey = await resolveSecretValue(slot.secretResourceName);
      const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;

      const upstream = await fetch(endpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": apiKey,
        },
        body: JSON.stringify({
          systemInstruction: systemInstruction ? { parts: [{ text: systemInstruction }] } : undefined,
          contents: [{ role: "user", parts: [{ text: prompt.trim() }] }],
        }),
      });

      if (upstream.status === 429) {
        slot.status = "QUOTA_EXCEEDED";
        slot.errorCount += 1;
        slot.cooldownUntilMs = Date.now() + 60_000;
        continue;
      }

      if (!upstream.ok) {
        slot.status = "COOLDOWN";
        slot.errorCount += 1;
        slot.cooldownUntilMs = Date.now() + 15_000;
        continue;
      }

      const data = await upstream.json();
      slot.usageCount += 1;
      slot.status = "ACTIVE";
      res.status(200).json({
        keySlotUsed: slot.keyId,
        model,
        planTier: quota.tier,
        response: data,
      });
      return;
    } catch {
      slot.status = "COOLDOWN";
      slot.errorCount += 1;
      slot.cooldownUntilMs = Date.now() + 15_000;
    }
  }
});

/**
 * Part 4: Server-side Google Play Billing Subscription Verification (`subscriptionsv2.get`).
 * Client purchase callbacks are NEVER trusted on their own.
 */
export const verifyPlayPurchase = onRequest({ cors: false, timeoutSeconds: 30 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }

  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded) {
    res.status(401).json({ error: "Authentication required" });
    return;
  }

  const { productId, purchaseToken, orderId } = req.body || {};
  if (
    typeof productId !== "string" ||
    typeof purchaseToken !== "string" ||
    !SAFE_TOKEN_REGEX.test(purchaseToken)
  ) {
    res.status(400).json({ error: "Valid productId and purchaseToken are required." });
    return;
  }

  const requestedTier = mapProductToTier(productId);
  if (!requestedTier) {
    res.status(400).json({ error: "Unrecognized subscription productId." });
    return;
  }

  const playAccessToken = process.env.GOOGLE_PLAY_API_ACCESS_TOKEN;
  if (!playAccessToken) {
    res.status(503).json({
      verified: false,
      error: "Google Play Developer API service credentials are not configured on the backend yet.",
    });
    return;
  }

  try {
    // 1. Verify subscription state directly with Google Play Android Publisher API v3
    const verifyUrl = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
      ANDROID_PACKAGE_NAME
    )}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchaseToken)}`;

    const playResp = await fetch(verifyUrl, {
      method: "GET",
      headers: { Authorization: `Bearer ${playAccessToken}` },
    });

    if (!playResp.ok) {
      res.status(402).json({ verified: false, error: "Google Play rejected the purchase token." });
      return;
    }

    const subData: any = await playResp.json();
    const lineItem = Array.isArray(subData.lineItems) ? subData.lineItems[0] : null;
    // Derive SKU strictly from Google Play's authoritative response (never trust client productId alone)
    const authoritativeProductId = String(lineItem?.productId || "").trim().toLowerCase();
    const planTier = mapProductToTier(authoritativeProductId);
    if (!planTier || authoritativeProductId !== productId.trim().toLowerCase()) {
      res.status(403).json({
        verified: false,
        error: "Purchased SKU from Google Play does not match requested productId.",
      });
      return;
    }

    const expiryIso: string | undefined = lineItem?.expiryTime;
    const expiryMs = expiryIso ? Date.parse(expiryIso) : 0;
    const subState: string = subData.subscriptionState || "SUBSCRIPTION_STATE_UNSPECIFIED";
    const autoRenewing = Boolean(lineItem?.autoRenewingPlan?.autoRenewEnabled);

    const mappedStatus =
      subState === "SUBSCRIPTION_STATE_ACTIVE"
        ? "active"
        : subState === "SUBSCRIPTION_STATE_CANCELED"
        ? "cancelled"
        : subState === "SUBSCRIPTION_STATE_IN_GRACE_PERIOD"
        ? "grace_period"
        : subState === "SUBSCRIPTION_STATE_ON_HOLD"
        ? "on_hold"
        : subState === "SUBSCRIPTION_STATE_PAUSED"
        ? "paused"
        : "expired";

    const isEntitled = (mappedStatus === "active" || mappedStatus === "cancelled" || mappedStatus === "grace_period") && expiryMs > Date.now();
    const effectiveTier = isEntitled ? planTier : "free";

    // 2. Acknowledge subscription on Google Play if not already acknowledged
    if (subData.acknowledgementState === "ACKNOWLEDGEMENT_STATE_PENDING") {
      const ackUrl = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${encodeURIComponent(
        ANDROID_PACKAGE_NAME
      )}/purchases/subscriptions/${encodeURIComponent(authoritativeProductId)}/tokens/${encodeURIComponent(purchaseToken)}:acknowledge`;
      await fetch(ackUrl, {
        method: "POST",
        headers: { Authorization: `Bearer ${playAccessToken}`, "Content-Type": "application/json" },
        body: JSON.stringify({ developerPayload: decoded.uid }),
      });
    }

    // 3. Read authoritative catalog price (never trust client-submitted price!)
    const catalogSnap = await db().collection("subscription_products").doc(planTier).get();
    const priceAmountMicros = Number(catalogSnap.data()?.priceAmountMicros ?? 0);
    const currencyCode = String(catalogSnap.data()?.currencyCode ?? "USD");

    // 4. Atomically update verified entitlement, verified purchase audit log, and user profile tier
    const safeOrderId = String(subData.latestOrderId || orderId || `GPA_${Date.now()}`).replace(/[^a-zA-Z0-9_-]/g, "_");
    const batch = db().batch();

    batch.set(
      db().collection("subscription_entitlements").doc(decoded.uid),
      {
        userId: decoded.uid,
        planTier: effectiveTier,
        status: mappedStatus,
        productId,
        autoRenewing,
        verifiedByBackend: true,
        currentPeriodStart: FieldValue.serverTimestamp(),
        expiresAt: expiryMs > 0 ? Timestamp.fromMillis(expiryMs) : FieldValue.serverTimestamp(),
        updatedAt: FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    batch.set(
      db().collection("purchase_records").doc(safeOrderId),
      {
        userId: decoded.uid,
        orderId: safeOrderId,
        productId,
        planTier,
        priceAmountMicros,
        currencyCode,
        purchaseState: isEntitled ? "verified" : "expired",
        verifiedByBackend: true,
        purchasedAt: FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    batch.set(
      db().collection("users").doc(decoded.uid),
      {
        planTier: effectiveTier,
        updatedAt: FieldValue.serverTimestamp(),
      },
      { merge: true }
    );

    await batch.commit();

    res.status(200).json({
      verified: true,
      planTier: effectiveTier,
      status: mappedStatus,
      autoRenewing,
      expiresAtMillis: expiryMs,
      orderId: safeOrderId,
    });
  } catch {
    res.status(500).json({ verified: false, error: "Backend verification error." });
  }
});

/**
 * Part 4: Role-based Admin Custom Claim manager (requires existing verified admin custom claim).
 */
export const adminSetCustomRole = onRequest({ cors: false }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded || !isVerifiedAdmin(decoded)) {
    res.status(403).json({ error: "Administrator role required." });
    return;
  }

  const { targetUid, isAdmin } = req.body || {};
  if (typeof targetUid !== "string" || !SAFE_UID_REGEX.test(targetUid) || typeof isAdmin !== "boolean") {
    res.status(400).json({ error: "Valid targetUid and boolean isAdmin are required." });
    return;
  }
  if (targetUid === decoded.uid && !isAdmin) {
    res.status(400).json({ error: "Administrators cannot revoke their own admin claim." });
    return;
  }

  await getAuth().setCustomUserClaims(targetUid, { admin: isAdmin, role: isAdmin ? "admin" : "user" });
  res.status(200).json({ updated: true, targetUid, admin: isAdmin });
});

/**
 * Part 4: Admin-only aggregated analytics endpoint from verified billing & usage collections.
 */
export const adminAnalyticsSummary = onRequest({ cors: false }, async (req, res) => {
  if (req.method !== "GET") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded || !isVerifiedAdmin(decoded)) {
    res.status(403).json({ error: "Administrator role required." });
    return;
  }

  const [usersSnap, entitlementsSnap, purchasesSnap, usageSnap] = await Promise.all([
    db().collection("users").get(),
    db().collection("subscription_entitlements").get(),
    db().collection("purchase_records").get(),
    db().collection("usage_records").get(),
  ]);

  let proUsers = 0;
  let ultraUsers = 0;
  entitlementsSnap.forEach((doc) => {
    const d = doc.data();
    const active = d.status === "active" || d.status === "cancelled" || d.status === "grace_period";
    if (active && d.planTier === "pro") proUsers += 1;
    if (active && d.planTier === "ultra") ultraUsers += 1;
  });

  const revenueByCurrency: Record<string, number> = {};
  purchasesSnap.forEach((doc) => {
    const d = doc.data();
    if (d.verifiedByBackend === true && d.purchaseState === "verified") {
      const code = String(d.currencyCode || "USD");
      revenueByCurrency[code] = (revenueByCurrency[code] || 0) + Number(d.priceAmountMicros || 0) / 1_000_000;
    }
  });

  res.status(200).json({
    totalUsers: usersSnap.size,
    activeSubscribers: proUsers + ultraUsers,
    freeUsers: Math.max(0, usersSnap.size - proUsers - ultraUsers),
    proUsers,
    ultraUsers,
    verifiedRevenueByCurrency: revenueByCurrency,
    totalUsageEvents: usageSnap.size,
    keyPoolHealth: KEY_POOL.map((k) => ({
      keyId: k.keyId,
      status: k.status,
      usageCount: k.usageCount,
      errorCount: k.errorCount,
    })),
  });
});
