const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_nova_123";
const BOB_UID = "bob_nova_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function validUserProfile(uid, ts) {
  return {
    userId: uid,
    displayName: "Nova Explorer",
    email: "explorer@example.com",
    photoUrl: "https://example.com/avatar.png",
    planTier: "free",
    onboardingComplete: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validUserPreferences(uid, ts) {
  return {
    userId: uid,
    voiceEnabled: true,
    hapticsEnabled: true,
    ambientOrbEffects: true,
    wakeWordEnabled: false,
    voiceSpeed: 1.0,
    preferredModel: "gemini-3.8-flash",
    privacyAnalyticsEnabled: false,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validChatSession(uid, ts) {
  return {
    userId: uid,
    title: "System Architecture Planning",
    preview: "Outline modular layers for Nova AI",
    mode: "chat",
    pinned: false,
    messageCount: 0,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validChatMessage(uid, sessionId, ts) {
  return {
    userId: uid,
    sessionId,
    role: "user",
    content: "Initialize workspace diagnostics",
    inputSource: "text",
    createdAt: ts,
  };
}

// --- 1. UNAUTHENTICATED ACCESS DENIAL ---

test("Unauthenticated users are denied across all collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID, past))
  );
  await assertFails(unauthDb.collection("user_preferences").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("chat_sessions").get());
  await assertFails(unauthDb.collection("chat_messages").get());
});

// --- 2. USERS COLLECTION ---

test("Users: owner can create, read, and partially update own profile; cannot escalate planTier or list users", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // Valid create (no photoUrl also works since optional)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID, created))
  );

  // Owner read succeeds
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());

  // Cross-user PII read fails
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());

  // List users is forbidden for everyone
  await assertFails(aliceDb.collection("users").get());

  // Valid partial update
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Nova Commander",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Privilege escalation (planTier -> pro) fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      planTier: "pro",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Shadow update with ghost field fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Tampered future timestamp fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "Future User",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Creating with planTier != free fails
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).set({
      ...validUserProfile(BOB_UID, created),
      planTier: "ultra",
    })
  );

  // Valid update with verified phoneNumber, authProviders, and lastSignInAt succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      phoneNumber: "+919876543210",
      authProviders: ["google.com", "phone"],
      lastSignInAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Storing sensitive credentials (password or otp) in users collection fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      password: "secret",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      otp: "123456",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

// --- 3. USER_PREFERENCES COLLECTION ---

test("UserPreferences: owner can create, read, update within bounds; cross-user & secret key injection fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb
      .collection("user_preferences")
      .doc(ALICE_UID)
      .set(validUserPreferences(ALICE_UID, created))
  );

  await assertSucceeds(aliceDb.collection("user_preferences").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("user_preferences").doc(ALICE_UID).get());

  // Valid partial update including Part 2 AI personalization fields
  await assertSucceeds(
    aliceDb.collection("user_preferences").doc(ALICE_UID).update({
      voiceSpeed: 1.25,
      preferredModel: "gemini-3.5-flash-lite",
      preferredLanguage: "hinglish",
      assistantName: "Nova Prime",
      responseStyle: "concise",
      voiceName: "en-in-x-ene-local",
      memoryEnabled: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Invalid language enum fails
  await assertFails(
    aliceDb.collection("user_preferences").doc(ALICE_UID).update({
      preferredLanguage: "klingon",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Out-of-bounds voiceSpeed fails
  await assertFails(
    aliceDb.collection("user_preferences").doc(ALICE_UID).update({
      voiceSpeed: 5.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Secret API key ghost field rejected
  await assertFails(
    aliceDb.collection("user_preferences").doc(ALICE_UID).update({
      geminiApiKey: "AIzaFakeKey123",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

// --- 4. CHAT_SESSIONS COLLECTION ---

test("ChatSessions: Kotlin-mirrored CRUD, filtered list query, and cross-user isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // Create without redundant "id" field (matches @DocumentId)
  await assertSucceeds(
    aliceDb.collection("chat_sessions").doc("session_001").set(validChatSession(ALICE_UID, created))
  );

  // Reject redundant "id" field on create
  await assertFails(
    aliceDb.collection("chat_sessions").doc("session_002").set({
      id: "session_002",
      ...validChatSession(ALICE_UID, created),
    })
  );

  // Filtered list query matching Kotlin repository succeeds
  await assertSucceeds(
    aliceDb.collection("chat_sessions").where("userId", "==", ALICE_UID).get()
  );

  // Unfiltered list query fails
  await assertFails(aliceDb.collection("chat_sessions").get());

  // Cross-user read & update fail
  await assertFails(bobDb.collection("chat_sessions").doc("session_001").get());
  await assertFails(
    bobDb.collection("chat_sessions").doc("session_001").update({
      title: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Owner partial update (rename + pin) succeeds
  await assertSucceeds(
    aliceDb.collection("chat_sessions").doc("session_001").update({
      title: "Updated Architecture",
      pinned: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Title-only rename succeeds
  await assertSucceeds(
    aliceDb.collection("chat_sessions").doc("session_001").update({
      title: "Renamed Conversation",
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // Immutable createdAt mutation fails
  await assertFails(
    aliceDb.collection("chat_sessions").doc("session_001").update({
      title: "Tampered",
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

// --- 5. CHAT_MESSAGES COLLECTION ---

test("ChatMessages: parent session ownership enforced, assistant responses allowed, immutable messages, scoped query passes", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  // Seed Alice's chat session
  await assertSucceeds(
    aliceDb.collection("chat_sessions").doc("session_001").set(validChatSession(ALICE_UID, created))
  );

  // Valid user message in Alice's own session succeeds
  await assertSucceeds(
    aliceDb
      .collection("chat_messages")
      .doc("msg_001")
      .set(validChatMessage(ALICE_UID, "session_001", created))
  );

  // Valid assistant message in Alice's own session succeeds
  await assertSucceeds(
    aliceDb
      .collection("chat_messages")
      .doc("msg_002")
      .set({
        ...validChatMessage(ALICE_UID, "session_001", created),
        role: "assistant",
        content: "## Diagnostics Ready\nAll systems are nominal.",
      })
  );

  // Orphaned message referencing non-existent session fails
  await assertFails(
    aliceDb
      .collection("chat_messages")
      .doc("msg_orphan")
      .set(validChatMessage(ALICE_UID, "nonexistent_session", created))
  );

  // Bob cannot post a message into Alice's session even with Bob's own userId
  await assertFails(
    bobDb
      .collection("chat_messages")
      .doc("msg_hijack")
      .set(validChatMessage(BOB_UID, "session_001", created))
  );

  // Scoped Kotlin query succeeds
  await assertSucceeds(
    aliceDb
      .collection("chat_messages")
      .where("userId", "==", ALICE_UID)
      .where("sessionId", "==", "session_001")
      .get()
  );

  // Unfiltered message query fails
  await assertFails(aliceDb.collection("chat_messages").get());

  // Messages are immutable (update denied)
  await assertFails(
    aliceDb.collection("chat_messages").doc("msg_001").update({
      content: "Edited history",
    })
  );

  // Owner can delete own message
  await assertSucceeds(aliceDb.collection("chat_messages").doc("msg_001").delete());
});

// --- 6. DEVICE_ACTION_HISTORY COLLECTION ---

test("DeviceActionHistory: owner CRUD, strict action allowlist, immutability, and cross-user isolation", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 3000);

  const validRecord = {
    userId: ALICE_UID,
    command: "Hey Nova, open Bluetooth settings",
    parsedIntent: "open_settings:bluetooth",
    actionAttempted: "open_settings",
    resultStatus: "success",
    resultSummary: "Opened Android Bluetooth settings.",
    createdAt: created,
  };

  // Unauthenticated access denied
  await assertFails(unauthDb.collection("device_action_history").get());

  // Owner create succeeds
  await assertSucceeds(
    aliceDb.collection("device_action_history").doc("act_001").set(validRecord)
  );

  // Scoped list query succeeds
  await assertSucceeds(
    aliceDb.collection("device_action_history").where("userId", "==", ALICE_UID).get()
  );

  // Unfiltered list query denied
  await assertFails(aliceDb.collection("device_action_history").get());

  // Cross-user read & delete denied
  await assertFails(bobDb.collection("device_action_history").doc("act_001").get());
  await assertFails(bobDb.collection("device_action_history").doc("act_001").delete());

  // Arbitrary / non-allowlisted action identifier rejected
  await assertFails(
    aliceDb.collection("device_action_history").doc("act_bad").set({
      ...validRecord,
      actionAttempted: "exec_shell",
    })
  );

  // Updates are immutable (denied)
  await assertFails(
    aliceDb.collection("device_action_history").doc("act_001").update({
      resultSummary: "Tampered",
    })
  );

  // Owner can clear/delete own history record
  await assertSucceeds(
    aliceDb.collection("device_action_history").doc("act_001").delete()
  );
});

// --- 7. SUBSCRIPTION ENTITLEMENTS & PURCHASE RECORDS (BACKEND-ONLY WRITES) ---

test("SubscriptionEntitlements & PurchaseRecords: owner reads own; ALL client writes (even admin client) are denied; cross-user blocked", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv.authenticatedContext("admin_uid_001", { admin: true }).firestore();
  const now = new Date(Date.now() - 2000);

  // Seed verified records via rules-disabled backend context (simulating Cloud Functions Admin SDK)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const backendDb = ctx.firestore();
    await backendDb.collection("subscription_entitlements").doc(ALICE_UID).set({
      userId: ALICE_UID,
      planTier: "pro",
      status: "active",
      productId: "nova_pro_monthly",
      autoRenewing: true,
      verifiedByBackend: true,
      currentPeriodStart: now,
      expiresAt: new Date(Date.now() + 30 * 86400 * 1000),
      updatedAt: now,
    });
    await backendDb.collection("purchase_records").doc("GPA_1234_5678").set({
      userId: ALICE_UID,
      orderId: "GPA_1234_5678",
      productId: "nova_pro_monthly",
      planTier: "pro",
      priceAmountMicros: 9990000,
      currencyCode: "USD",
      purchaseState: "verified",
      verifiedByBackend: true,
      purchasedAt: now,
    });
  });

  // Owner can read own entitlement & own purchase history
  await assertSucceeds(aliceDb.collection("subscription_entitlements").doc(ALICE_UID).get());
  await assertSucceeds(
    aliceDb.collection("purchase_records").where("userId", "==", ALICE_UID).get()
  );

  // Cross-user read denied
  await assertFails(bobDb.collection("subscription_entitlements").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("purchase_records").doc("GPA_1234_5678").get());
  await assertFails(aliceDb.collection("purchase_records").get());

  // Ordinary user CANNOT forge or upgrade own entitlement
  await assertFails(
    aliceDb.collection("subscription_entitlements").doc(ALICE_UID).update({
      planTier: "ultra",
      status: "active",
      updatedAt: now,
    })
  );
  await assertFails(
    bobDb.collection("subscription_entitlements").doc(BOB_UID).set({
      userId: BOB_UID,
      planTier: "ultra",
      status: "active",
      autoRenewing: true,
      verifiedByBackend: true,
      updatedAt: now,
    })
  );

  // Ordinary user CANNOT forge purchase records
  await assertFails(
    bobDb.collection("purchase_records").doc("GPA_FAKE_999").set({
      userId: BOB_UID,
      orderId: "GPA_FAKE_999",
      productId: "nova_ultra_monthly",
      planTier: "ultra",
      priceAmountMicros: 0,
      currencyCode: "USD",
      purchaseState: "verified",
      verifiedByBackend: true,
      purchasedAt: now,
    })
  );

  // Admin can read analytics lists across entitlements & purchases, but still cannot client-write verified receipts
  await assertSucceeds(adminDb.collection("subscription_entitlements").get());
  await assertSucceeds(adminDb.collection("purchase_records").get());
  await assertFails(adminDb.collection("purchase_records").doc("GPA_1234_5678").delete());
});

// --- 8. ADMIN ROLE-BASED ACCESS CONTROL (CUSTOM CLAIMS) ---

test("Admin RBAC: ordinary users blocked from admin config & user listing; verified custom-claim admin allowed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const adminDb = testEnv.authenticatedContext("admin_uid_001", { admin: true }).firestore();
  const now = new Date(Date.now() - 2000);

  const validProduct = {
    planTier: "pro",
    displayName: "Nova Pro",
    tagline: "High-capacity Gemini & premium voice",
    playProductId: "nova_pro_monthly",
    basePlanId: "monthly-auto",
    fallbackPriceLabel: "$9.99 / mo",
    priceAmountMicros: 9990000,
    currencyCode: "USD",
    billingPeriod: "monthly",
    badge: "MOST POPULAR",
    features: ["150 daily AI messages", "Premium voice assistant"],
    active: true,
    sortOrder: 1,
    updatedAt: now,
  };

  const validLimit = {
    planTier: "pro",
    dailyAiMessages: 150,
    monthlyAiMessages: 3000,
    dailyVoiceRequests: 80,
    maxHistorySessions: 200,
    allowedModels: ["gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-4-argon"],
    priorityProcessing: false,
    premiumVoiceEnabled: true,
    extendedPersonalizationEnabled: true,
    updatedAt: now,
  };

  const validFlag = {
    title: "Priority Gemini Queue",
    description: "Enables low-latency priority processing for Ultra subscribers",
    enabled: true,
    minimumTier: "ultra",
    updatedAt: now,
  };

  // Ordinary user CANNOT write plans, limits, feature flags, or list users
  await assertFails(aliceDb.collection("subscription_products").doc("pro").set(validProduct));
  await assertFails(aliceDb.collection("usage_limits").doc("pro").set(validLimit));
  await assertFails(aliceDb.collection("feature_flags").doc("priority_queue").set(validFlag));
  await assertFails(aliceDb.collection("users").get());

  // Verified Admin (custom claim admin: true) CAN manage configurable plans, limits, flags, and list users
  await assertSucceeds(adminDb.collection("subscription_products").doc("pro").set(validProduct));
  await assertSucceeds(adminDb.collection("usage_limits").doc("pro").set(validLimit));
  await assertSucceeds(adminDb.collection("feature_flags").doc("priority_queue").set(validFlag));
  await assertSucceeds(adminDb.collection("users").get());

  // Signed-in users CAN read plans, limits, and feature flags
  await assertSucceeds(aliceDb.collection("subscription_products").get());
  await assertSucceeds(aliceDb.collection("usage_limits").get());
  await assertSucceeds(aliceDb.collection("feature_flags").get());
});

// --- 9. USAGE RECORDS (APPEND-ONLY USER TELEMETRY) ---

test("UsageRecords: owner can append and read own records; cannot tamper/delete; admin can read all", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv.authenticatedContext("admin_uid_001", { admin: true }).firestore();
  const now = new Date(Date.now() - 2000);

  const validUsage = {
    userId: ALICE_UID,
    usageType: "ai_message",
    modelId: "gemini-3.8-flash",
    planTier: "free",
    dayKey: "2026-11-26",
    monthKey: "2026-11",
    tokenEstimate: 420,
    createdAt: now,
  };

  await assertSucceeds(aliceDb.collection("usage_records").doc("usg_001").set(validUsage));
  await assertSucceeds(aliceDb.collection("usage_records").where("userId", "==", ALICE_UID).get());
  await assertSucceeds(adminDb.collection("usage_records").get());

  // Cross-user read & unfiltered user list denied
  await assertFails(bobDb.collection("usage_records").doc("usg_001").get());
  await assertFails(aliceDb.collection("usage_records").get());

  // Users cannot erase or modify usage records to bypass quotas
  await assertFails(aliceDb.collection("usage_records").doc("usg_001").delete());
  await assertFails(
    aliceDb.collection("usage_records").doc("usg_001").update({ tokenEstimate: 0 })
  );
});


