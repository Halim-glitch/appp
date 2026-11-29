package com.example.core.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.UserPreferences
import com.example.services.voice.NovaSpeechProfile
import com.example.services.voice.NovaVoicePreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.novaLocalStudioDataStore by preferencesDataStore(name = "nova_local_studio_prefs")

enum class VisualCoreMode(val wireId: String, val displayName: String) {
    CLASSIC_ORB("classic_orb", "3D Glowing Orb"),
    CYBER_AVATAR("cyber_avatar", "Cyber Anime Avatar");

    companion object {
        fun fromWireId(raw: String?): VisualCoreMode =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: CLASSIC_ORB
    }
}

enum class PersonaPreset(
    val wireId: String,
    val label: String,
    val promptTemplate: String
) {
    FRIENDLY(
        wireId = "friendly",
        label = "Friendly",
        promptTemplate = "Respond concisely, warmly, and naturally like a real human personal assistant with JARVIS-style efficiency and genuine friendly warmth. Match the user's language (Hindi, Hinglish, or English) effortlessly."
    ),
    PROFESSIONAL(
        wireId = "professional",
        label = "Professional",
        promptTemplate = "Act as a sharp, executive-level personal assistant. Deliver crisp, accurate answers with clear action points and a calm, polished tone."
    ),
    JARVIS(
        wireId = "jarvis",
        label = "Jarvis Mode",
        promptTemplate = "Speak like J.A.R.V.I.S. — calm, witty, hyper-competent, warm, and futuristic. Address the user respectfully, report device actions cleanly, and assist with understated precision."
    ),
    CUSTOM(
        wireId = "custom",
        label = "Custom",
        promptTemplate = ""
    );

    companion object {
        fun fromWireId(raw: String?): PersonaPreset =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: FRIENDLY
    }
}

data class LocalStudioSettings(
    val visualCoreMode: VisualCoreMode = VisualCoreMode.CLASSIC_ORB,
    val personaPreset: PersonaPreset = PersonaPreset.FRIENDLY,
    val customSystemPrompt: String = "",
    val selectedVoiceId: String = NovaVoicePreset.NOVA_SWEET.id,
    val voicePlaybackSpeed: Float = NovaVoicePreset.NOVA_SWEET.defaultSpeed,
    val voicePitch: Float = NovaVoicePreset.NOVA_SWEET.defaultPitch,
    val brandName: String = DEFAULT_BRAND_NAME,
    val assistantCallsign: String = DEFAULT_ASSISTANT_CALLSIGN,
    val creatorName: String = DEFAULT_CREATOR_NAME,
    val backgroundHandsFreeEnabled: Boolean = false,
    val preferredLanguage: String = UserPreferences.LANG_ENGLISH
) {
    val resolvedBrandName: String
        get() = brandName.trim().ifBlank { DEFAULT_BRAND_NAME }

    val resolvedCallsign: String
        get() = assistantCallsign.trim().ifBlank { DEFAULT_ASSISTANT_CALLSIGN }

    val resolvedCreatorName: String
        get() = creatorName.trim().ifBlank { DEFAULT_CREATOR_NAME }

    val resolvedPreferredLanguage: String
        get() = normalizePreferredLanguage(preferredLanguage)

    val speechRecognizerLocale: String
        get() = speechRecognizerLocaleFor(resolvedPreferredLanguage)

    /**
     * Returns the active system persona prompt to inject into AI requests.
     * Uses the saved custom prompt whenever non-blank, or the selected preset template.
     */
    fun effectiveSystemPersonaPrompt(): String {
        val custom = customSystemPrompt.trim()
        if (custom.isNotEmpty()) return custom
        return personaPreset.promptTemplate
    }

    fun toSpeechProfile(languagePreference: String = resolvedPreferredLanguage): NovaSpeechProfile = NovaSpeechProfile(
        selectedVoiceId = selectedVoiceId.ifBlank { NovaVoicePreset.NOVA_SWEET.id },
        speed = voicePlaybackSpeed.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED),
        pitch = voicePitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH),
        languagePreference = normalizePreferredLanguage(languagePreference)
    )

    companion object {
        const val DEFAULT_BRAND_NAME = "Nova AI"
        const val DEFAULT_ASSISTANT_CALLSIGN = "Nova"
        const val DEFAULT_CREATOR_NAME = "BlueIcon Studio"

        /**
         * Normalizes any language code or alias into one of [UserPreferences.SUPPORTED_LANGUAGES].
         */
        fun normalizePreferredLanguage(raw: String?): String {
            return when (raw?.trim()?.lowercase(Locale.US)) {
                "hi", "hi-in", "hindi" -> UserPreferences.LANG_HINDI
                "hinglish", "hi-en" -> UserPreferences.LANG_HINGLISH
                "en", "en-us", "en-in", "english" -> UserPreferences.LANG_ENGLISH
                else -> UserPreferences.LANG_ENGLISH
            }
        }

        /**
         * Maps user language preference (Hindi, Hinglish, English) to the Android SpeechRecognizer locale tag.
         */
        fun speechRecognizerLocaleFor(languagePreference: String?): String {
            return when (normalizePreferredLanguage(languagePreference)) {
                UserPreferences.LANG_HINDI -> "hi-IN"
                UserPreferences.LANG_HINGLISH -> "en-IN"
                else -> "en-US"
            }
        }
    }
}

/**
 * Local Jetpack DataStore persistence for:
 * - White-label Brand Identity (App/Brand Name, Wake-Word Callsign, Creator/Company Name)
 * - Background Hands-Free Wake-Word Service toggle & synced preferred language
 * - Visual core style (3D Orb vs Cyber Anime Avatar)
 * - Custom AI Behavior & Persona System Prompt
 * - AI Voice Studio selection (Native Audio / Neural Voice ID, Playback Speed, and Tone Pitch)
 */
class LocalNovaPreferencesStore(private val context: Context) {

    private val keyVisualCoreMode = stringPreferencesKey("visual_core_mode")
    private val keyPersonaPreset = stringPreferencesKey("persona_preset")
    private val keyCustomSystemPrompt = stringPreferencesKey("custom_system_prompt")
    private val keySelectedVoiceId = stringPreferencesKey("selected_voice_id")
    private val keyVoicePlaybackSpeed = floatPreferencesKey("voice_playback_speed")
    private val keyVoicePitch = floatPreferencesKey("voice_pitch")
    private val keyBrandName = stringPreferencesKey("white_label_brand_name")
    private val keyAssistantCallsign = stringPreferencesKey("white_label_assistant_callsign")
    private val keyCreatorName = stringPreferencesKey("white_label_creator_name")
    private val keyBackgroundHandsFree = booleanPreferencesKey("background_hands_free_enabled")
    private val keyPreferredLanguage = stringPreferencesKey("preferred_language")

    val studioSettings: Flow<LocalStudioSettings> = context.novaLocalStudioDataStore.data
        .map { prefs ->
            val voiceId = prefs[keySelectedVoiceId]?.takeIf { it.isNotBlank() }
                ?: NovaVoicePreset.NOVA_SWEET.id
            val preset = NovaVoicePreset.fromId(voiceId)
            LocalStudioSettings(
                visualCoreMode = VisualCoreMode.fromWireId(prefs[keyVisualCoreMode]),
                personaPreset = PersonaPreset.fromWireId(prefs[keyPersonaPreset]),
                customSystemPrompt = prefs[keyCustomSystemPrompt].orEmpty(),
                selectedVoiceId = voiceId,
                voicePlaybackSpeed = (prefs[keyVoicePlaybackSpeed]
                    ?: preset?.defaultSpeed
                    ?: NovaVoicePreset.NOVA_SWEET.defaultSpeed)
                    .coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED),
                voicePitch = (prefs[keyVoicePitch]
                    ?: preset?.defaultPitch
                    ?: NovaVoicePreset.NOVA_SWEET.defaultPitch)
                    .coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH),
                brandName = prefs[keyBrandName]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: LocalStudioSettings.DEFAULT_BRAND_NAME,
                assistantCallsign = prefs[keyAssistantCallsign]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: LocalStudioSettings.DEFAULT_ASSISTANT_CALLSIGN,
                creatorName = prefs[keyCreatorName]?.trim()?.takeIf { it.isNotEmpty() }
                    ?: LocalStudioSettings.DEFAULT_CREATOR_NAME,
                backgroundHandsFreeEnabled = prefs[keyBackgroundHandsFree] ?: false,
                preferredLanguage = LocalStudioSettings.normalizePreferredLanguage(prefs[keyPreferredLanguage])
            )
        }
        .catch { emit(LocalStudioSettings()) }

    suspend fun setVisualCoreMode(mode: VisualCoreMode) {
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyVisualCoreMode] = mode.wireId
        }
    }

    suspend fun saveCustomBehavior(
        preset: PersonaPreset,
        customPrompt: String
    ) {
        val cleanPrompt = customPrompt.trim().take(MAX_SYSTEM_PROMPT_CHARS)
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyPersonaPreset] = preset.wireId
            prefs[keyCustomSystemPrompt] = cleanPrompt
        }
    }

    suspend fun saveWhiteLabelIdentity(
        brandName: String,
        assistantCallsign: String,
        creatorName: String
    ) {
        val cleanBrand = brandName.trim().take(MAX_BRAND_FIELD_CHARS)
            .ifEmpty { LocalStudioSettings.DEFAULT_BRAND_NAME }
        val cleanCallsign = assistantCallsign.trim().take(MAX_CALLSIGN_CHARS)
            .ifEmpty { LocalStudioSettings.DEFAULT_ASSISTANT_CALLSIGN }
        val cleanCreator = creatorName.trim().take(MAX_BRAND_FIELD_CHARS)
            .ifEmpty { LocalStudioSettings.DEFAULT_CREATOR_NAME }

        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyBrandName] = cleanBrand
            prefs[keyAssistantCallsign] = cleanCallsign
            prefs[keyCreatorName] = cleanCreator
        }
    }

    suspend fun setBackgroundHandsFreeEnabled(enabled: Boolean) {
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyBackgroundHandsFree] = enabled
        }
    }

    suspend fun setPreferredLanguage(languageCode: String) {
        val normalized = LocalStudioSettings.normalizePreferredLanguage(languageCode)
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyPreferredLanguage] = normalized
        }
    }

    suspend fun saveVoiceSelection(
        voiceId: String,
        tunedSpeed: Float? = null,
        tunedPitch: Float? = null
    ) {
        val cleanId = voiceId.trim().ifBlank { NovaVoicePreset.NOVA_SWEET.id }
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keySelectedVoiceId] = cleanId
            if (tunedSpeed != null) {
                prefs[keyVoicePlaybackSpeed] =
                    tunedSpeed.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED)
            }
            if (tunedPitch != null) {
                prefs[keyVoicePitch] =
                    tunedPitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH)
            }
        }
    }

    suspend fun setVoiceSpeed(speed: Float) {
        val clamped = speed.coerceIn(NovaSpeechProfile.MIN_SPEED, NovaSpeechProfile.MAX_SPEED)
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyVoicePlaybackSpeed] = clamped
        }
    }

    suspend fun setVoicePitch(pitch: Float) {
        val clamped = pitch.coerceIn(NovaSpeechProfile.MIN_PITCH, NovaSpeechProfile.MAX_PITCH)
        context.novaLocalStudioDataStore.edit { prefs ->
            prefs[keyVoicePitch] = clamped
        }
    }

    companion object {
        const val MAX_SYSTEM_PROMPT_CHARS = 1500
        const val MAX_BRAND_FIELD_CHARS = 48
        const val MAX_CALLSIGN_CHARS = 32
    }
}
