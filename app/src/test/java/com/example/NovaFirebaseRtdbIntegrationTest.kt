package com.example

import com.example.services.admin.AdminRepository
import com.example.services.rtdb.AccountStatus
import com.example.services.rtdb.NovaAccessGateResult
import com.example.services.rtdb.NovaApiKeyHasher
import com.example.services.rtdb.NovaAppConfig
import com.example.services.rtdb.NovaPlanId
import com.example.services.rtdb.NovaRtdbAccessPolicy
import com.example.services.rtdb.NovaRtdbDateKeys
import com.example.services.rtdb.NovaRtdbDefaults
import com.example.services.rtdb.NovaUserRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NovaFirebaseRtdbIntegrationTest {

    private val fixedNow = 1_760_000_000_000L // Deterministic UTC timestamp
    private val todayKey = NovaRtdbDateKeys.utcDayKey(fixedNow)
    private val monthKey = NovaRtdbDateKeys.utcMonthKey(fixedNow)

    @Test
    fun `blocked and disabled accounts immediately lose AI access`() {
        val blockedUser = NovaUserRecord(
            uid = "u_blocked",
            email = "blocked@example.com",
            accountStatus = AccountStatus.BLOCKED.wireValue,
            statusReason = "Abuse detected",
            subscriptionPlan = NovaPlanId.PRO.wireValue
        )
        val blockedResult = NovaRtdbAccessPolicy.evaluateAccess(
            uid = blockedUser.uid,
            user = blockedUser,
            plans = NovaRtdbDefaults.plans,
            appConfig = NovaAppConfig(),
            nowMillis = fixedNow
        )
        assertTrue(blockedResult is NovaAccessGateResult.Blocked)
        assertEquals(NovaRtdbAccessPolicy.CODE_ACCOUNT_BLOCKED, (blockedResult as NovaAccessGateResult.Blocked).code)
        assertTrue(blockedResult.isAccountRestriction)

        val disabledUser = blockedUser.copy(
            uid = "u_disabled",
            accountStatus = AccountStatus.DISABLED.wireValue,
            statusReason = "Paused by admin"
        )
        val disabledResult = NovaRtdbAccessPolicy.evaluateAccess(
            uid = disabledUser.uid,
            user = disabledUser,
            plans = NovaRtdbDefaults.plans,
            appConfig = NovaAppConfig(),
            nowMillis = fixedNow
        )
        assertTrue(disabledResult is NovaAccessGateResult.Blocked)
        assertEquals(NovaRtdbAccessPolicy.CODE_ACCOUNT_DISABLED, (disabledResult as NovaAccessGateResult.Blocked).code)
    }

    @Test
    fun `expired paid subscription is automatically detected`() {
        val expiredPro = NovaUserRecord(
            uid = "u_expired",
            email = "pro@example.com",
            accountStatus = AccountStatus.ACTIVE.wireValue,
            subscriptionPlan = NovaPlanId.PRO.wireValue,
            subscriptionExpiryAt = fixedNow - 60_000L
        )
        assertEquals(AccountStatus.EXPIRED, expiredPro.effectiveAccountStatusAt(fixedNow))
        val gate = NovaRtdbAccessPolicy.evaluateAccess(
            uid = expiredPro.uid,
            user = expiredPro,
            plans = NovaRtdbDefaults.plans,
            appConfig = NovaAppConfig(),
            nowMillis = fixedNow
        )
        assertTrue(gate is NovaAccessGateResult.Blocked)
        val blocked = gate as NovaAccessGateResult.Blocked
        assertEquals(NovaRtdbAccessPolicy.CODE_SUBSCRIPTION_EXPIRED, blocked.code)
        assertTrue(blocked.isExpired)
    }

    @Test
    fun `daily and monthly quotas enforce limits and reset automatically on new UTC period`() {
        val overDailyFree = NovaUserRecord(
            uid = "u_free_cap",
            email = "free@example.com",
            accountStatus = AccountStatus.ACTIVE.wireValue,
            subscriptionPlan = NovaPlanId.FREE.wireValue,
            dailyRequestLimit = 100,
            monthlyRequestLimit = 2000,
            dailyUsage = 100,
            monthlyUsage = 250,
            dailyResetDate = todayKey,
            monthlyResetKey = monthKey
        )
        val blockedDaily = NovaRtdbAccessPolicy.evaluateAccess(
            uid = overDailyFree.uid,
            user = overDailyFree,
            plans = NovaRtdbDefaults.plans,
            appConfig = NovaAppConfig(),
            nowMillis = fixedNow
        )
        assertTrue(blockedDaily is NovaAccessGateResult.Blocked)
        assertEquals(NovaRtdbAccessPolicy.CODE_DAILY_QUOTA_EXCEEDED, (blockedDaily as NovaAccessGateResult.Blocked).code)

        // Next UTC day -> daily usage resets automatically to 0
        val nextDayMillis = fixedNow + 86_400_000L
        val allowedNextDay = NovaRtdbAccessPolicy.evaluateAccess(
            uid = overDailyFree.uid,
            user = overDailyFree,
            plans = NovaRtdbDefaults.plans,
            appConfig = NovaAppConfig(),
            nowMillis = nextDayMillis
        )
        assertTrue(allowedNextDay is NovaAccessGateResult.Allowed)
        assertEquals(0, (allowedNextDay as NovaAccessGateResult.Allowed).dailyUsed)
        assertEquals(100, allowedNextDay.remainingDaily)
    }

    @Test
    fun `maintenance mode blocks regular users but allows verified admin`() {
        val user = NovaUserRecord(uid = "u_regular", email = "user@example.com")
        val cfg = NovaAppConfig(maintenanceMode = true, maintenanceMessage = "Upgrading servers")

        val userGate = NovaRtdbAccessPolicy.evaluateAccess(
            uid = user.uid,
            user = user,
            plans = NovaRtdbDefaults.plans,
            appConfig = cfg,
            nowMillis = fixedNow,
            isAdmin = false
        )
        assertTrue(userGate is NovaAccessGateResult.Blocked)
        assertTrue((userGate as NovaAccessGateResult.Blocked).isMaintenance)

        val adminGate = NovaRtdbAccessPolicy.evaluateAccess(
            uid = user.uid,
            user = user,
            plans = NovaRtdbDefaults.plans,
            appConfig = cfg,
            nowMillis = fixedNow,
            isAdmin = true
        )
        assertTrue(adminGate is NovaAccessGateResult.Allowed)
    }

    @Test
    fun `admin user search filters accurately by email uid and name`() {
        val users = listOf(
            NovaUserRecord(uid = "uid_alpha_1", email = "alice@nova.ai", displayName = "Alice"),
            NovaUserRecord(uid = "uid_beta_2", email = "bob@gmail.com", displayName = "Bob")
        )
        assertEquals(1, AdminRepository.filterUsers(users, "alice@nova").size)
        assertEquals("uid_beta_2", AdminRepository.filterUsers(users, "beta_2").single().uid)
        assertEquals(2, AdminRepository.filterUsers(users, "").size)
    }

    @Test
    fun `api key generator produces secure random keys and irreversible sha256 hashes`() {
        val k1 = NovaApiKeyHasher.generateSecureUserKey()
        val k2 = NovaApiKeyHasher.generateSecureUserKey()
        assertNotEquals(k1.rawKey, k2.rawKey)
        assertNotEquals(k1.sha256Hash, k2.sha256Hash)
        assertEquals(64, k1.sha256Hash.length)
        assertNotEquals(k1.rawKey, k1.sha256Hash)
        assertEquals(k1.sha256Hash, NovaApiKeyHasher.sha256Hex(k1.rawKey))
    }

    @Test
    fun `rtdb security rules enforce zero trust and block permissive wildcards`() {
        val rulesFile = listOf(
            File("database.rules.json"),
            File("../database.rules.json")
        ).firstOrNull { it.exists() }
        assertTrue("database.rules.json must exist at project root", rulesFile != null)
        val content = rulesFile!!.readText()
        assertFalse("Rules must NEVER contain .read: true", content.contains("\".read\": true"))
        assertFalse("Rules must NEVER contain .write: true", content.contains("\".write\": true"))
        assertTrue(content.contains("\"adminUids\""))
        assertTrue(content.contains("\"requestLocks\""))
        assertTrue(content.contains("!newData.hasChild('password')"))
    }

    @Test
    fun `rtdb import json contains all required nova nodes and default plan quotas`() {
        val importFile = listOf(
            File("firebase/novaai-rtdb-import.json"),
            File("../firebase/novaai-rtdb-import.json")
        ).firstOrNull { it.exists() }
        assertTrue("firebase/novaai-rtdb-import.json must exist", importFile != null)
        val content = importFile!!.readText()
        listOf(
            "\"nova\"",
            "\"appConfig\"",
            "\"plans\"",
            "\"users\"",
            "\"usage\"",
            "\"adminUids\"",
            "\"announcements\"",
            "\"apiKeyHashes\"",
            "\"requestLocks\"",
            "\"dailyRequestLimit\": 100",
            "\"dailyRequestLimit\": 1000"
        ).forEach { token ->
            assertTrue("Missing $token in RTDB import JSON", content.contains(token))
        }
    }
}
