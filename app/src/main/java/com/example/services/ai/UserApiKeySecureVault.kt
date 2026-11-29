package com.example.services.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction for encrypting/decrypting user-supplied API keys at rest.
 * Production builds always use [AndroidKeystoreAesGcmCipher].
 */
interface VaultCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encodedCiphertext: String): String
}

/**
 * Hardware/TEE-backed Android Keystore AES-256-GCM cipher.
 * Each encryption generates a fresh 12-byte GCM IV via AndroidKeyStore.
 * Fails closed (never stores plaintext) if Android Keystore is unavailable.
 */
class AndroidKeystoreAesGcmCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : VaultCipher {

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()

        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun encrypt(plaintext: String): String {
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            "$ivB64:$dataB64"
        } catch (e: Exception) {
            throw SecurityException("Unable to encrypt API key with Android Keystore.", e)
        }
    }

    override fun decrypt(encodedCiphertext: String): String {
        val parts = encodedCiphertext.split(":")
        if (parts.size != 2) {
            throw SecurityException("Stored encrypted key blob is malformed.")
        }
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val decrypted = cipher.doFinal(data)
            String(decrypted, StandardCharsets.UTF_8)
        } catch (e: Exception) {
            throw SecurityException("Unable to decrypt API key with Android Keystore.", e)
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "nova_user_gemini_api_vault_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}

interface KeyVaultPersistence {
    fun readString(key: String): String?
    fun writeString(key: String, value: String)
    fun remove(key: String)
}

class SharedPrefsKeyVaultPersistence(
    context: Context,
    fileName: String = VAULT_PREFS_NAME
) : KeyVaultPersistence {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)

    override fun readString(key: String): String? = prefs.getString(key, null)

    override fun writeString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        const val VAULT_PREFS_NAME = "nova_gemini_keystore_vault"
    }
}

data class LocalVaultSettings(
    val useUserKeysWhenAvailable: Boolean = true,
    val selectedDirectModel: String = DirectGeminiModels.DEFAULT_DIRECT_MODEL,
    val currentActiveKeyId: String? = null,
    val lastTestResultSummary: String? = null,
    val lastTestStatus: GeminiKeyHealthStatus? = null,
    val lastLatencyMs: Long? = null,
    val lastTestedModel: String? = null
)

/**
 * Local-only Android Keystore-backed vault for user-entered Gemini API keys
 * and their persistent status memory.
 *
 * Security invariants:
 * - Raw keys are encrypted individually with AES-256-GCM before hitting disk.
 * - Metadata JSON contains only masked previews and redacted diagnostics.
 * - Vault file is excluded from Android Auto Backup and device transfer.
 * - Keys are never synced to Firebase Firestore or logged to Logcat.
 */
open class UserApiKeySecureVault(
    private val persistence: KeyVaultPersistence,
    private val cipher: VaultCipher = AndroidKeystoreAesGcmCipher()
) {
    constructor(context: Context) : this(
        persistence = SharedPrefsKeyVaultPersistence(context),
        cipher = AndroidKeystoreAesGcmCipher()
    )

    @Synchronized
    fun saveRawKey(keyId: String, rawApiKey: String) {
        val clean = rawApiKey.trim()
        require(clean.isNotEmpty()) { "API key cannot be empty." }
        val encrypted = cipher.encrypt(clean)
        persistence.writeString(secretPrefKey(keyId), encrypted)
    }

    @Synchronized
    fun readRawKey(keyId: String): String? {
        val encrypted = persistence.readString(secretPrefKey(keyId)) ?: return null
        return try {
            cipher.decrypt(encrypted)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun deleteRawKey(keyId: String) {
        persistence.remove(secretPrefKey(keyId))
    }

    @Synchronized
    open fun saveRecords(records: List<ManagedUserGeminiKey>) {
        val array = JSONArray()
        for (record in records) {
            val obj = JSONObject().apply {
                put("id", record.id)
                put("label", record.label)
                put("maskedKey", record.maskedKey)
                put("enabled", record.enabled)
                put("isPreferred", record.isPreferred)
                put("status", record.status.name)
                if (record.lastSuccessfulTestAtMs != null) put("lastSuccessfulTestAtMs", record.lastSuccessfulTestAtMs)
                if (record.lastTestedAtMs != null) put("lastTestedAtMs", record.lastTestedAtMs)
                if (record.lastLatencyMs != null) put("lastLatencyMs", record.lastLatencyMs)
                if (record.lastError != null) put("lastError", ApiKeyRedactor.redact(record.lastError))
                if (record.lastModelUsed != null) put("lastModelUsed", record.lastModelUsed)
                put("quotaStatus", record.quotaStatus.name)
                if (record.cooldownStartTimeMs != null) put("cooldownStartTimeMs", record.cooldownStartTimeMs)
                if (record.retryEligibleAtMs != null) put("retryEligibleAtMs", record.retryEligibleAtMs)
                if (record.providerRetryAfterSeconds != null) put("providerRetryAfterSeconds", record.providerRetryAfterSeconds)
                put("isRetryResetEstimated", record.isRetryResetEstimated)
                put("successCount", record.successCount)
                put("failureCount", record.failureCount)
                put("createdAtMs", record.createdAtMs)
            }
            array.put(obj)
        }
        persistence.writeString(KEY_METADATA_JSON, array.toString())
    }

    @Synchronized
    open fun loadRecords(): List<ManagedUserGeminiKey> {
        val rawJson = persistence.readString(KEY_METADATA_JSON) ?: return emptyList()
        return try {
            val array = JSONArray(rawJson)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    add(
                        ManagedUserGeminiKey(
                            id = id,
                            label = obj.optString("label", "Gemini Key"),
                            maskedKey = obj.optString("maskedKey", "••••••••"),
                            enabled = obj.optBoolean("enabled", true),
                            isPreferred = obj.optBoolean("isPreferred", false),
                            status = parseStatus(obj.optString("status")),
                            lastSuccessfulTestAtMs = obj.optNullableLong("lastSuccessfulTestAtMs"),
                            lastTestedAtMs = obj.optNullableLong("lastTestedAtMs"),
                            lastLatencyMs = obj.optNullableLong("lastLatencyMs"),
                            lastError = obj.optNullableString("lastError"),
                            lastModelUsed = obj.optNullableString("lastModelUsed"),
                            quotaStatus = parseQuotaState(obj.optString("quotaStatus")),
                            cooldownStartTimeMs = obj.optNullableLong("cooldownStartTimeMs"),
                            retryEligibleAtMs = obj.optNullableLong("retryEligibleAtMs"),
                            providerRetryAfterSeconds = obj.optNullableLong("providerRetryAfterSeconds"),
                            isRetryResetEstimated = obj.optBoolean("isRetryResetEstimated", false),
                            successCount = obj.optInt("successCount", 0),
                            failureCount = obj.optInt("failureCount", 0),
                            createdAtMs = obj.optLong("createdAtMs", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    open fun saveSettings(settings: LocalVaultSettings) {
        val obj = JSONObject().apply {
            put("useUserKeysWhenAvailable", settings.useUserKeysWhenAvailable)
            put("selectedDirectModel", settings.selectedDirectModel)
            if (settings.currentActiveKeyId != null) put("currentActiveKeyId", settings.currentActiveKeyId)
            if (settings.lastTestResultSummary != null) {
                put("lastTestResultSummary", ApiKeyRedactor.redact(settings.lastTestResultSummary))
            }
            if (settings.lastTestStatus != null) put("lastTestStatus", settings.lastTestStatus.name)
            if (settings.lastLatencyMs != null) put("lastLatencyMs", settings.lastLatencyMs)
            if (settings.lastTestedModel != null) put("lastTestedModel", settings.lastTestedModel)
        }
        persistence.writeString(KEY_SETTINGS_JSON, obj.toString())
    }

    @Synchronized
    open fun loadSettings(): LocalVaultSettings {
        val raw = persistence.readString(KEY_SETTINGS_JSON) ?: return LocalVaultSettings()
        return try {
            val obj = JSONObject(raw)
            val model = obj.optString("selectedDirectModel", DirectGeminiModels.DEFAULT_DIRECT_MODEL)
                .takeIf { ApiKeyRedactor.isValidModelId(it) }
                ?: DirectGeminiModels.DEFAULT_DIRECT_MODEL
            LocalVaultSettings(
                useUserKeysWhenAvailable = obj.optBoolean("useUserKeysWhenAvailable", true),
                selectedDirectModel = model,
                currentActiveKeyId = obj.optNullableString("currentActiveKeyId"),
                lastTestResultSummary = obj.optNullableString("lastTestResultSummary"),
                lastTestStatus = obj.optNullableString("lastTestStatus")?.let { parseStatus(it) },
                lastLatencyMs = obj.optNullableLong("lastLatencyMs"),
                lastTestedModel = obj.optNullableString("lastTestedModel")
            )
        } catch (_: Exception) {
            LocalVaultSettings()
        }
    }

    private fun secretPrefKey(keyId: String): String = "secret_blob_$keyId"

    private fun parseStatus(raw: String): GeminiKeyHealthStatus {
        val parsed = runCatching { GeminiKeyHealthStatus.valueOf(raw) }
            .getOrDefault(GeminiKeyHealthStatus.UNTESTED)
        // Never restore a stale transient TESTING state after process restart
        return if (parsed == GeminiKeyHealthStatus.TESTING) GeminiKeyHealthStatus.UNTESTED else parsed
    }

    private fun parseQuotaState(raw: String): QuotaHealthState =
        runCatching { QuotaHealthState.valueOf(raw) }.getOrDefault(QuotaHealthState.UNKNOWN)

    private fun JSONObject.optNullableLong(name: String): Long? =
        if (has(name) && !isNull(name)) optLong(name) else null

    private fun JSONObject.optNullableString(name: String): String? =
        if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotBlank() } else null

    private companion object {
        const val KEY_METADATA_JSON = "managed_keys_metadata_v1"
        const val KEY_SETTINGS_JSON = "managed_keys_settings_v1"
    }
}
