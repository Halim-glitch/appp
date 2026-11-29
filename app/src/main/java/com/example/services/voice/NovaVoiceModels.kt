package com.example.services.voice

/**
 * Gender classification used to match curated AI voice personas to the best
 * Gemini Native Audio voice and highest-quality Google Neural TTS voice on-device.
 */
enum class NovaVoiceGender {
    FEMALE,
    MALE
}

/**
 * Curated ultra-natural human-like AI voice personas for NOVA AI.
 * Each preset maps to both a Gemini Native Audio voice (Aoede, Kore, Charon, Puck)
 * and tuned prosody / Google Neural Network TTS voice preferences.
 */
enum class NovaVoicePreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val badgeLabel: String,
    val geminiVoiceName: String,
    val gender: NovaVoiceGender,
    val defaultSpeed: Float,
    val defaultPitch: Float,
    val previewSampleHindi: String,
    val previewSampleEnglish: String,
    val prosodyDirective: String,
    val preferredAndroidVoiceHints: List<String>
) {
    NOVA_SWEET(
        id = "nova_sweet",
        displayName = "Nova Sweet",
        subtitle = "Female · Warm & Melodic",
        badgeLabel = "Aoede · Neural",
        geminiVoiceName = "Aoede",
        gender = NovaVoiceGender.FEMALE,
        defaultSpeed = 0.96f,
        defaultPitch = 1.04f,
        previewSampleHindi = "नमस्ते! मैं आपकी Nova असिस्टेंट हूँ, मेरी आवाज़ आपको कैसी लगी?",
        previewSampleEnglish = "Hello! I'm Nova, your personal AI assistant. How does my voice sound to you?",
        prosodyDirective = "Speak with a warm, sweet, melodic, gentle human female voice and smooth natural pacing.",
        preferredAndroidVoiceHints = listOf(
            "hi-in-x-hia-network",
            "hi-in-x-hic-network",
            "en-in-x-ena-network",
            "en-in-x-enc-network",
            "en-us-x-tpf-network",
            "en-us-x-sfg-network",
            "hia", "hic", "ena", "enc", "tpf", "sfg", "female"
        )
    ),
    AAROHI_NATURAL(
        id = "aarohi_natural",
        displayName = "Aarohi Natural",
        subtitle = "Female · Soft & Expressive",
        badgeLabel = "Kore · Indian Neural",
        geminiVoiceName = "Kore",
        gender = NovaVoiceGender.FEMALE,
        defaultSpeed = 0.95f,
        defaultPitch = 1.06f,
        previewSampleHindi = "नमस्ते दोस्त! मैं आरोही हूँ, आपकी हर बात सुनने और मदद करने के लिए हमेशा तैयार।",
        previewSampleEnglish = "Hi there! I'm Aarohi — soft, expressive, and always ready to help you.",
        prosodyDirective = "Speak in a soft, caring, expressive Indian female voice with gentle warmth and clear diction.",
        preferredAndroidVoiceHints = listOf(
            "hi-in-x-hic-network",
            "en-in-x-enc-network",
            "en-in-x-ahp-network",
            "hi-in-x-hia-network",
            "en-in-x-ena-network",
            "hic", "enc", "ahp", "hia", "ena", "female"
        )
    ),
    JARVIS_PRIME(
        id = "jarvis_prime",
        displayName = "Jarvis Prime",
        subtitle = "Male · Deep & Calm",
        badgeLabel = "Charon · Deep Neural",
        geminiVoiceName = "Charon",
        gender = NovaVoiceGender.MALE,
        defaultSpeed = 0.96f,
        defaultPitch = 0.94f,
        previewSampleHindi = "नमस्कार सर। मैं जार्विस प्राइम हूँ, सभी सिस्टम ऑनलाइन हैं। बताइए, क्या सेवा करूँ?",
        previewSampleEnglish = "Good day. Jarvis Prime is online and all neural systems are ready at your command.",
        prosodyDirective = "Speak with a deep, calm, composed, intelligent male voice like a refined futuristic butler.",
        preferredAndroidVoiceHints = listOf(
            "en-gb-x-gbd-network",
            "en-in-x-end-network",
            "en-in-x-ene-network",
            "hi-in-x-hid-network",
            "en-us-x-tpd-network",
            "en-us-x-iom-network",
            "gbd", "end", "ene", "hid", "tpd", "iom", "male"
        )
    ),
    ARJUN_FRIENDLY(
        id = "arjun_friendly",
        displayName = "Arjun Friendly",
        subtitle = "Male · Energetic & Casual",
        badgeLabel = "Puck · Casual Neural",
        geminiVoiceName = "Puck",
        gender = NovaVoiceGender.MALE,
        defaultSpeed = 1.00f,
        defaultPitch = 0.98f,
        previewSampleHindi = "हाय दोस्त! मैं अर्जुन हूँ, एकदम मस्त और दोस्ताना अंदाज़ में आपकी मदद के लिए तैयार!",
        previewSampleEnglish = "Hey friend! I'm Arjun — upbeat, natural, and ready to jump into anything with you.",
        prosodyDirective = "Speak with an upbeat, friendly, conversational, energetic young male voice.",
        preferredAndroidVoiceHints = listOf(
            "hi-in-x-hie-network",
            "hi-in-x-hid-network",
            "en-in-x-ene-network",
            "en-in-x-end-network",
            "en-us-x-iom-network",
            "hie", "hid", "ene", "end", "iom", "male"
        )
    );

    fun previewLineForLanguage(languagePreference: String): String {
        return when (languagePreference.lowercase()) {
            "hi", "hinglish" -> previewSampleHindi
            else -> previewSampleHindi // Warm Hindi-English signature preview matches user's preferred showcase
        }
    }

    companion object {
        fun fromId(id: String?): NovaVoicePreset? {
            if (id.isNullOrBlank()) return null
            return entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
        }
    }
}

/**
 * Dynamically scanned system Android TTS voice (prioritizing high-quality Hindi & Indian-English neural voices).
 */
data class VoiceOption(
    val id: String,
    val label: String,
    val localeTag: String,
    val isNeuralHighQuality: Boolean = false,
    val isNetworkVoice: Boolean = false,
    val qualityScore: Int = 0
)

/**
 * Active voice synthesis parameters applied across both Chat (Spoken Responses) and Voice Orb screens.
 */
data class NovaSpeechProfile(
    val selectedVoiceId: String = NovaVoicePreset.NOVA_SWEET.id,
    val speed: Float = NovaVoicePreset.NOVA_SWEET.defaultSpeed,
    val pitch: Float = NovaVoicePreset.NOVA_SWEET.defaultPitch,
    val languagePreference: String = "en"
) {
    val activePreset: NovaVoicePreset?
        get() = NovaVoicePreset.fromId(selectedVoiceId)

    val effectiveSpeed: Float
        get() = speed.coerceIn(MIN_SPEED, MAX_SPEED)

    val effectivePitch: Float
        get() = pitch.coerceIn(MIN_PITCH, MAX_PITCH)

    companion object {
        const val MIN_SPEED = 0.75f
        const val MAX_SPEED = 1.50f
        const val MIN_PITCH = 0.75f
        const val MAX_PITCH = 1.30f
    }
}
