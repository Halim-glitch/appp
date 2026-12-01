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
import { getDatabase, ServerValue } from "firebase-admin/database";
import { getFirestore, FieldValue, Timestamp } from "firebase-admin/firestore";
import { SecretManagerServiceClient } from "@google-cloud/secret-manager";
import crypto from "crypto";

const RTDB_URL =
  process.env.NOVA_RTDB_URL || "https://mera-app-5cbc1-default-rtdb.firebaseio.com/";

initializeApp({ databaseURL: RTDB_URL });
const secretClient = new SecretManagerServiceClient();
const FIRESTORE_DB_ID =
  process.env.NOVA_FIRESTORE_DB_ID || "ai-studio-android-novaai-7a936082-b360-4674-8fd8-37a00dda0ea8";
const ANDROID_PACKAGE_NAME = process.env.NOVA_ANDROID_PACKAGE || "com.aistudio.novaai.k7m4xp";

function db() {
  return getFirestore(FIRESTORE_DB_ID);
}

function rtdb() {
  return getDatabase();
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

// ================================================================================================
// NOVA AI — FIREBASE REALTIME DATABASE (/nova) AUTHORITATIVE SAAS BACKEND
// ================================================================================================

const ALLOWED_RTDB_PLANS = new Set(["free", "basic", "pro", "premium"]);
const ALLOWED_ACCOUNT_STATUSES = new Set(["active", "disabled", "blocked", "expired"]);
const MILLIS_PER_DAY = 86_400_000;

function utcDayKey(nowMs: number): string {
  return new Date(nowMs).toISOString().slice(0, 10);
}

function utcMonthKey(nowMs: number): string {
  return new Date(nowMs).toISOString().slice(0, 7);
}

async function isVerifiedRtdbAdmin(decoded: DecodedIdToken): Promise<boolean> {
  if (isVerifiedAdmin(decoded)) return true;
  const snap = await rtdb().ref(`nova/adminUids/${decoded.uid}`).get();
  return snap.val() === true;
}

/**
 * Authoritative user initializer under `/nova/users/{uid}`.
 * Clients NEVER set their own status, plan, or request limits.
 */
export const bootstrapNovaUser = onRequest({ cors: false, timeoutSeconds: 20 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded) {
    res.status(401).json({ error: "Authentication required." });
    return;
  }

  const rawDisplayName = typeof req.body?.displayName === "string" ? req.body.displayName.trim().slice(0, 80) : "";
  const safeName = rawDisplayName || decoded.name || (decoded.email ? decoded.email.split("@")[0] : "Nova User");

  const [cfgSnap, userSnap] = await Promise.all([
    rtdb().ref("nova/appConfig").get(),
    rtdb().ref(`nova/users/${decoded.uid}`).get(),
  ]);
  const defaultPlanId = ALLOWED_RTDB_PLANS.has(String(cfgSnap.val()?.defaultPlan || "free"))
    ? String(cfgSnap.val()?.defaultPlan || "free")
    : "free";
  const planSnap = await rtdb().ref(`nova/plans/${defaultPlanId}`).get();
  const planData = planSnap.val() || {};
  const now = Date.now();

  if (!userSnap.exists()) {
    await rtdb().ref(`nova/users/${decoded.uid}`).set({
      uid: decoded.uid,
      email: decoded.email || "",
      displayName: safeName,
      accountStatus: "active",
      statusReason: "",
      registeredAt: ServerValue.TIMESTAMP,
      lastActiveAt: ServerValue.TIMESTAMP,
      subscriptionPlan: defaultPlanId,
      subscriptionStartAt: now,
      subscriptionExpiryAt: 0,
      dailyRequestLimit: Number(planData.dailyRequestLimit ?? 100),
      monthlyRequestLimit: Number(planData.monthlyRequestLimit ?? 2000),
      totalRequestCount: 0,
      dailyUsage: 0,
      monthlyUsage: 0,
      successfulRequests: 0,
      failedRequests: 0,
      dailyResetDate: utcDayKey(now),
      monthlyResetKey: utcMonthKey(now),
    });
  } else {
    await rtdb().ref(`nova/users/${decoded.uid}`).update({
      email: decoded.email || userSnap.val()?.email || "",
      displayName: safeName,
      lastActiveAt: ServerValue.TIMESTAMP,
    });
  }

  res.status(200).json({ initialized: true, uid: decoded.uid });
});

/**
 * Authoritative protected AI gateway backed by Realtime Database `/nova`:
 * 1. Verifies Firebase Auth ID token
 * 2. Validates maintenance mode, accountStatus (active/disabled/blocked/expired), plan & expiry using server clock
 * 3. Acquires per-user concurrency lock under `/nova/requestLocks/{uid}`
 * 4. Runs atomic RTDB transaction on `/nova/users/{uid}` enforcing daily & monthly limits with automatic UTC resets
 * 5. Calls Gemini using server-side Secret Manager API keys
 * 6. Records metadata-only usage telemetry under `/nova/usage/{uid}/{eventId}` (never stores private chat transcripts)
 */
export const novaProtectedAiRequest = onRequest({ cors: false, timeoutSeconds: 60 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded) {
    res.status(401).json({ error: "Invalid or missing Firebase Auth token." });
    return;
  }

  const { prompt, model = "gemini-3.8-flash", requestType = "chat", systemInstruction } = req.body || {};
  if (typeof prompt !== "string" || !prompt.trim() || prompt.length > 16_000) {
    res.status(400).json({ error: "Prompt must be a non-empty string up to 16,000 characters." });
    return;
  }
  if (typeof model !== "string" || !ALLOWED_GEMINI_MODELS.has(model)) {
    res.status(400).json({ error: "Unsupported model identifier." });
    return;
  }
  const safeReqType = requestType === "voice" ? "voice" : "chat";

  const [cfgSnap, isAdmin, plansSnap] = await Promise.all([
    rtdb().ref("nova/appConfig").get(),
    isVerifiedRtdbAdmin(decoded),
    rtdb().ref("nova/plans").get(),
  ]);
  const appConfig = cfgSnap.val() || {};
  if (appConfig.maintenanceMode === true && !isAdmin) {
    res.status(503).json({
      error: appConfig.maintenanceMessage || "Nova AI is in maintenance mode.",
      code: "maintenance_mode",
    });
    return;
  }

  const now = Date.now();
  const today = utcDayKey(now);
  const month = utcMonthKey(now);
  const plans = plansSnap.val() || {};

  // Concurrency lock under /nova/requestLocks/{uid}
  const lockRef = rtdb().ref(`nova/requestLocks/${decoded.uid}`);
  const lockTx = await lockRef.transaction((current) => {
    if (current && current.lockedUntil && Number(current.lockedUntil) > now) {
      return; // Abort: concurrent request already in flight
    }
    return { lockedAt: now, lockedUntil: now + 25_000 };
  });
  if (!lockTx.committed) {
    res.status(429).json({ error: "Another AI request is already in progress. Please wait a moment." });
    return;
  }

  try {
    // Atomic quota & account-status transaction on /nova/users/{uid}
    const userRef = rtdb().ref(`nova/users/${decoded.uid}`);
    let denial: { status: number; code: string; error: string } | null = null;
    let updatedLimits = { dailyUsed: 0, dailyLimit: 100, monthlyUsed: 0, monthlyLimit: 2000 };

    const txResult = await userRef.transaction((current) => {
      const user = current || {
        uid: decoded.uid,
        email: decoded.email || "",
        displayName: decoded.name || "Nova User",
        accountStatus: "active",
        subscriptionPlan: "free",
        registeredAt: now,
        dailyRequestLimit: 100,
        monthlyRequestLimit: 2000,
        totalRequestCount: 0,
        dailyUsage: 0,
        monthlyUsage: 0,
        successfulRequests: 0,
        failedRequests: 0,
        dailyResetDate: today,
        monthlyResetKey: month,
      };

      const status = String(user.accountStatus || "active").toLowerCase();
      if (status === "blocked") {
        denial = { status: 403, code: "account_blocked", error: user.statusReason || "Your account has been blocked by an administrator." };
        return;
      }
      if (status === "disabled") {
        denial = { status: 403, code: "account_disabled", error: user.statusReason || "Your account is disabled by an administrator." };
        return;
      }

      const planId = ALLOWED_RTDB_PLANS.has(String(user.subscriptionPlan || "free"))
        ? String(user.subscriptionPlan || "free")
        : "free";
      const expiryAt = Number(user.subscriptionExpiryAt || 0);
      if (planId !== "free" && expiryAt > 0 && expiryAt <= now) {
        user.accountStatus = "expired";
        denial = { status: 402, code: "subscription_expired", error: "Your subscription has expired. Please renew to continue." };
        return user;
      }
      if (status === "expired") {
        denial = { status: 402, code: "subscription_expired", error: "Your subscription has expired." };
        return;
      }

      const planDef = plans[planId] || {};
      if (planDef.enabled === false && !isAdmin) {
        denial = { status: 403, code: "plan_disabled", error: "Your current plan is temporarily disabled." };
        return;
      }

      const dailyLimit = Number(user.dailyRequestLimit || planDef.dailyRequestLimit || 100);
      const monthlyLimit = Number(user.monthlyRequestLimit || planDef.monthlyRequestLimit || 2000);
      const currentDaily = user.dailyResetDate === today ? Number(user.dailyUsage || 0) : 0;
      const currentMonthly = user.monthlyResetKey === month ? Number(user.monthlyUsage || 0) : 0;

      if (!isAdmin && currentDaily >= dailyLimit) {
        denial = { status: 429, code: "daily_quota_exceeded", error: `Daily request limit reached (${currentDaily}/${dailyLimit}). Resets at UTC midnight.` };
        return;
      }
      if (!isAdmin && currentMonthly >= monthlyLimit) {
        denial = { status: 429, code: "monthly_quota_exceeded", error: `Monthly request limit reached (${currentMonthly}/${monthlyLimit}).` };
        return;
      }

      user.dailyResetDate = today;
      user.monthlyResetKey = month;
      user.dailyUsage = currentDaily + 1;
      user.monthlyUsage = currentMonthly + 1;
      user.totalRequestCount = Number(user.totalRequestCount || 0) + 1;
      user.lastActiveAt = now;
      updatedLimits = {
        dailyUsed: user.dailyUsage,
        dailyLimit,
        monthlyUsed: user.monthlyUsage,
        monthlyLimit,
      };
      return user;
    });

    if (denial) {
      const d = denial as { status: number; code: string; error: string };
      res.status(d.status).json({ error: d.error, code: d.code });
      return;
    }
    if (!txResult.committed) {
      res.status(503).json({ error: "Could not reserve request quota. Please retry." });
      return;
    }

    // Execute Gemini upstream using server-side Secret Manager pool
    const attempted = new Set<string>();
    let replyText = "";
    let inputTokens = 0;
    let outputTokens = 0;
    let totalTokens = 0;
    let succeeded = false;

    while (true) {
      const slot = pickNextSlot(Date.now());
      if (!slot || attempted.has(slot.keyId)) break;
      attempted.add(slot.keyId);
      try {
        const apiKey = await resolveSecretValue(slot.secretResourceName);
        const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`;
        const upstream = await fetch(endpoint, {
          method: "POST",
          headers: { "Content-Type": "application/json", "x-goog-api-key": apiKey },
          body: JSON.stringify({
            systemInstruction: systemInstruction ? { parts: [{ text: String(systemInstruction).slice(0, 4000) }] } : undefined,
            contents: [{ role: "user", parts: [{ text: prompt.trim() }] }],
          }),
        });
        if (!upstream.ok) {
          slot.errorCount += 1;
          slot.status = upstream.status === 429 ? "QUOTA_EXCEEDED" : "COOLDOWN";
          slot.cooldownUntilMs = Date.now() + (upstream.status === 429 ? 60_000 : 15_000);
          continue;
        }
        const data: any = await upstream.json();
        replyText = data?.candidates?.[0]?.content?.parts?.map((p: any) => p?.text || "").join("") || "";
        inputTokens = Number(data?.usageMetadata?.promptTokenCount || 0);
        outputTokens = Number(data?.usageMetadata?.candidatesTokenCount || 0);
        totalTokens = Number(data?.usageMetadata?.totalTokenCount || inputTokens + outputTokens);
        slot.usageCount += 1;
        slot.status = "ACTIVE";
        succeeded = true;
        break;
      } catch {
        slot.errorCount += 1;
        slot.status = "COOLDOWN";
        slot.cooldownUntilMs = Date.now() + 15_000;
      }
    }

    // Record success/failure counters & metadata-only usage log under /nova/usage/{uid}
    const counterField = succeeded ? "successfulRequests" : "failedRequests";
    await userRef.child(counterField).transaction((v) => Number(v || 0) + 1);
    const estimatedCostUsd = Number(((totalTokens / 1_000_000) * 0.35).toFixed(6));
    await rtdb().ref(`nova/usage/${decoded.uid}`).push({
      uid: decoded.uid,
      provider: "gemini",
      modelName: model,
      requestType: safeReqType,
      timestamp: ServerValue.TIMESTAMP,
      success: succeeded,
      inputTokens,
      outputTokens,
      totalTokens,
      estimatedCostUsd,
    });

    if (!succeeded) {
      res.status(503).json({ error: "AI provider is temporarily unavailable. Please try again." });
      return;
    }

    res.status(200).json({
      text: replyText,
      model,
      totalTokens,
      ...updatedLimits,
    });
  } finally {
    await lockRef.remove().catch(() => undefined);
  }
});

/**
 * Verified Admin endpoint for managing users under `/nova/users/{targetUid}`:
 * actions: set_status | change_plan | set_limits | extend_expiry | reset_usage
 */
export const adminManageUser = onRequest({ cors: false, timeoutSeconds: 30 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded || !(await isVerifiedRtdbAdmin(decoded))) {
    res.status(403).json({ error: "Administrator privileges required." });
    return;
  }

  const { action, targetUid } = req.body || {};
  if (typeof targetUid !== "string" || !SAFE_UID_REGEX.test(targetUid)) {
    res.status(400).json({ error: "Valid targetUid is required." });
    return;
  }

  const userRef = rtdb().ref(`nova/users/${targetUid}`);
  const now = Date.now();

  if (action === "set_status") {
    const status = String(req.body.accountStatus || "").toLowerCase();
    if (!ALLOWED_ACCOUNT_STATUSES.has(status)) {
      res.status(400).json({ error: "Invalid accountStatus." });
      return;
    }
    const reason = typeof req.body.statusReason === "string" ? req.body.statusReason.trim().slice(0, 200) : "";
    await userRef.update({ accountStatus: status, statusReason: reason });
    res.status(200).json({ updated: true, targetUid, accountStatus: status });
    return;
  }

  if (action === "change_plan") {
    const planId = String(req.body.subscriptionPlan || "").toLowerCase();
    if (!ALLOWED_RTDB_PLANS.has(planId)) {
      res.status(400).json({ error: "Invalid subscriptionPlan." });
      return;
    }
    const durationDays = Math.max(0, Math.min(3650, Number(req.body.durationDays ?? 30)));
    const dailyLimit = Math.max(0, Math.min(1_000_000, Number(req.body.dailyRequestLimit ?? 100)));
    const monthlyLimit = Math.max(dailyLimit, Math.min(30_000_000, Number(req.body.monthlyRequestLimit ?? 2000)));
    const expiryAt = planId === "free" || durationDays === 0 ? 0 : now + durationDays * MILLIS_PER_DAY;
    await userRef.update({
      subscriptionPlan: planId,
      subscriptionStartAt: now,
      subscriptionExpiryAt: expiryAt,
      dailyRequestLimit: dailyLimit,
      monthlyRequestLimit: monthlyLimit,
      accountStatus: "active",
      statusReason: "",
    });
    res.status(200).json({ updated: true, targetUid, subscriptionPlan: planId, subscriptionExpiryAt: expiryAt });
    return;
  }

  if (action === "set_limits") {
    const dailyLimit = Math.max(0, Math.min(1_000_000, Number(req.body.dailyRequestLimit)));
    const monthlyLimit = Math.max(dailyLimit, Math.min(30_000_000, Number(req.body.monthlyRequestLimit)));
    await userRef.update({ dailyRequestLimit: dailyLimit, monthlyRequestLimit: monthlyLimit });
    res.status(200).json({ updated: true, targetUid, dailyRequestLimit: dailyLimit, monthlyRequestLimit: monthlyLimit });
    return;
  }

  if (action === "extend_expiry") {
    const extraDays = Math.max(1, Math.min(3650, Number(req.body.extraDays ?? 30)));
    const snap = await userRef.child("subscriptionExpiryAt").get();
    const base = Math.max(now, Number(snap.val() || 0));
    const nextExpiry = base + extraDays * MILLIS_PER_DAY;
    await userRef.update({ subscriptionExpiryAt: nextExpiry, accountStatus: "active", statusReason: "" });
    res.status(200).json({ updated: true, targetUid, subscriptionExpiryAt: nextExpiry });
    return;
  }

  if (action === "reset_usage") {
    await userRef.update({
      dailyUsage: 0,
      monthlyUsage: 0,
      dailyResetDate: utcDayKey(now),
      monthlyResetKey: utcMonthKey(now),
    });
    res.status(200).json({ updated: true, targetUid, reset: true });
    return;
  }

  res.status(400).json({ error: "Unsupported admin action." });
});

/**
 * Verified Admin endpoint to configure or enable/disable plans under `/nova/plans/{planId}`.
 */
export const adminManagePlan = onRequest({ cors: false, timeoutSeconds: 20 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded || !(await isVerifiedRtdbAdmin(decoded))) {
    res.status(403).json({ error: "Administrator privileges required." });
    return;
  }

  const planId = String(req.body?.planId || "").toLowerCase();
  if (!ALLOWED_RTDB_PLANS.has(planId)) {
    res.status(400).json({ error: "Invalid planId." });
    return;
  }
  const dailyLimit = Math.max(0, Math.min(1_000_000, Number(req.body.dailyRequestLimit ?? 100)));
  const monthlyLimit = Math.max(dailyLimit, Math.min(30_000_000, Number(req.body.monthlyRequestLimit ?? 2000)));
  const durationDays = Math.max(0, Math.min(3650, Number(req.body.durationDays ?? 30)));
  const price = Math.max(0, Number(req.body.price ?? 0));

  await rtdb().ref(`nova/plans/${planId}`).update({
    planId,
    name: String(req.body.name || planId).trim().slice(0, 40),
    price,
    currency: String(req.body.currency || "USD").trim().slice(0, 6),
    billingPeriod: String(req.body.billingPeriod || "monthly").trim().slice(0, 24),
    dailyRequestLimit: dailyLimit,
    monthlyRequestLimit: monthlyLimit,
    durationDays,
    enabled: Boolean(req.body.enabled),
  });
  res.status(200).json({ updated: true, planId });
});

/**
 * Verified Admin endpoint to toggle maintenance mode and runtime config under `/nova/appConfig`.
 */
export const adminManageAppConfig = onRequest({ cors: false, timeoutSeconds: 20 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded || !(await isVerifiedRtdbAdmin(decoded))) {
    res.status(403).json({ error: "Administrator privileges required." });
    return;
  }

  const maintenanceMode = Boolean(req.body?.maintenanceMode);
  const maintenanceMessage = String(req.body?.maintenanceMessage || "Nova AI is undergoing maintenance.")
    .trim()
    .slice(0, 240);

  await rtdb().ref("nova/appConfig").update({
    maintenanceMode,
    maintenanceMessage,
    updatedAt: ServerValue.TIMESTAMP,
  });
  res.status(200).json({ updated: true, maintenanceMode });
});

/**
 * Generates, rotates, or revokes hashed user API keys under `/nova/apiKeyHashes/{keyId}`.
 * Stores ONLY the SHA-256 hash — raw keys are returned ONCE on creation/rotation and never stored.
 */
export const manageUserApiKey = onRequest({ cors: false, timeoutSeconds: 20 }, async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({ error: "Method not allowed" });
    return;
  }
  const decoded = await verifyBearerToken(req.headers.authorization);
  if (!decoded) {
    res.status(401).json({ error: "Authentication required." });
    return;
  }

  const { action, keyId, label = "Personal Key" } = req.body || {};

  if (action === "create" || action === "rotate") {
    if (action === "rotate" && typeof keyId === "string" && SAFE_UID_REGEX.test(keyId)) {
      const existing = await rtdb().ref(`nova/apiKeyHashes/${keyId}`).get();
      if (existing.exists() && existing.val()?.uid === decoded.uid) {
        await rtdb().ref(`nova/apiKeyHashes/${keyId}`).update({ revoked: true });
      }
    }
    const rawKey = `nova_live_${crypto.randomBytes(24).toString("hex")}`;
    const sha256Hash = crypto.createHash("sha256").update(rawKey, "utf8").digest("hex");
    const newKeyId = `key_${crypto.randomBytes(8).toString("hex")}`;
    await rtdb().ref(`nova/apiKeyHashes/${newKeyId}`).set({
      keyId: newKeyId,
      uid: decoded.uid,
      label: String(label).trim().slice(0, 60) || "Personal Key",
      sha256Hash,
      prefix: `${rawKey.slice(0, 14)}…`,
      revoked: false,
      rotatedFromKeyId: action === "rotate" && typeof keyId === "string" ? keyId : "",
      createdAt: ServerValue.TIMESTAMP,
      lastUsedAt: 0,
      requestCount: 0,
    });
    res.status(200).json({ keyId: newKeyId, rawKey, prefix: `${rawKey.slice(0, 14)}…` });
    return;
  }

  if (action === "revoke" && typeof keyId === "string" && SAFE_UID_REGEX.test(keyId)) {
    const ref = rtdb().ref(`nova/apiKeyHashes/${keyId}`);
    const snap = await ref.get();
    if (!snap.exists() || (snap.val()?.uid !== decoded.uid && !(await isVerifiedRtdbAdmin(decoded)))) {
      res.status(403).json({ error: "Not authorized to revoke this key." });
      return;
    }
    await ref.update({ revoked: true });
    res.status(200).json({ revoked: true, keyId });
    return;
  }

  res.status(400).json({ error: "Invalid API key action." });
});

