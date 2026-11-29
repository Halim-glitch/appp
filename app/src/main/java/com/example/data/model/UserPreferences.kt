package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserPreferences(
    @DocumentId val id: String = "",
    val userId: String = "",
    val voiceEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val ambientOrbEffects: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val voiceSpeed: Double = 1.0,
    val preferredModel: String = DEFAULT_GEMINI_MODEL,
    val privacyAnalyticsEnabled: Boolean = false,
    val preferredLanguage: String = LANG_ENGLISH,
    val assistantName: String = DEFAULT_ASSISTANT_NAME,
    val responseStyle: String = STYLE_BALANCED,
    val voiceName: String = "",
    val memoryEnabled: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
        const val FLASH_25_GEMINI_MODEL = "gemini-2.5-flash"
        const val FAST_GEMINI_MODEL = "gemini-3.5-flash-lite"
        const val PRO_GEMINI_MODEL = "gemini-4-argon"
        const val DEFAULT_ASSISTANT_NAME = "Nova"

        const val LANG_ENGLISH = "en-US"
        const val LANG_HINDI = "hi-IN"
        const val LANG_HINGLISH = "hinglish"

        const val STYLE_CONCISE = "concise"
        const val STYLE_BALANCED = "balanced"
        const val STYLE_DETAILED = "detailed"
        const val STYLE_CREATIVE = "creative"

        val SUPPORTED_MODELS = listOf(
            FLASH_25_GEMINI_MODEL,
            DEFAULT_GEMINI_MODEL,
            FAST_GEMINI_MODEL,
            PRO_GEMINI_MODEL
        )

        val SUPPORTED_LANGUAGES = listOf(
            LANG_ENGLISH,
            LANG_HINDI,
            LANG_HINGLISH
        )

        val SUPPORTED_RESPONSE_STYLES = listOf(
            STYLE_CONCISE,
            STYLE_BALANCED,
            STYLE_DETAILED,
            STYLE_CREATIVE
        )
    }
}
