package com.example.services.voice

/**
 * Result of scanning a speech recognition transcript for the user's configured wake-word callsign.
 *
 * Examples with callsign = "Jarvis":
 * - "Hey Jarvis" -> triggered = true, inlineCommand = ""
 * - "Hey Jarvis turn on the flashlight" -> triggered = true, inlineCommand = "turn on the flashlight"
 * - "Jarvis, lock my phone" -> triggered = true, inlineCommand = "lock my phone"
 * - "What is the weather?" -> triggered = false, inlineCommand = ""
 */
data class WakeDetectionResult(
    val triggered: Boolean,
    val matchedWakePhrase: String = "",
    val inlineCommand: String = ""
)

/**
 * Pure, zero-dependency, dynamic Wake-Word Detector that adapts immediately to any custom
 * white-label Callsign configured in Profile & Core (e.g. "Nova", "Jarvis", "Friday", "Aura").
 */
object WakeWordDetector {

    private val GREETING_PREFIXES = listOf(
        "hey",
        "ok",
        "okay",
        "hi",
        "hello",
        "yo",
        "suno",
        "sun",
        "oye",
        "arey",
        "हे",
        "हाय",
        "ओके",
        "सुनो"
    )

    /**
     * Common speech-recognizer phonetic aliases for popular callsigns (including Hindi Devanagari).
     */
    private val PHONETIC_ALIASES: Map<String, List<String>> = mapOf(
        "nova" to listOf("nova", "नोवा", "नवा", "noah", "nove"),
        "jarvis" to listOf("jarvis", "जार्विस", "जर्विस"),
        "friday" to listOf("friday", "फ्राइडे"),
        "aura" to listOf("aura", "ऑरा", "ओरा")
    )

    fun detect(transcript: String, callsign: String): WakeDetectionResult {
        val cleaned = transcript.trim()
        val normalizedCallsign = callsign.trim().ifBlank { "Nova" }
        if (cleaned.isEmpty()) return WakeDetectionResult(triggered = false)

        val variants = buildCallsignVariants(normalizedCallsign)
        val prefixAlternation = GREETING_PREFIXES.joinToString("|") { Regex.escape(it) }

        for (variant in variants) {
            val escapedVariant = Regex.escape(variant)

            // 1. Explicit greeting + callsign anywhere in utterance (e.g. "Hey Nova, open YouTube")
            val prefixedPattern = Regex(
                pattern = "(?:^|[\\s,.;:!?])((?:$prefixAlternation)\\s+$escapedVariant)(?:[\\s,.;:!?]+(.*))?$",
                option = RegexOption.IGNORE_CASE
            )
            val prefixedMatch = prefixedPattern.find(cleaned)
            if (prefixedMatch != null) {
                val phrase = prefixedMatch.groupValues[1].trim()
                val trailing = cleanInlineCommand(prefixedMatch.groupValues.getOrNull(2).orEmpty())
                return WakeDetectionResult(
                    triggered = true,
                    matchedWakePhrase = phrase,
                    inlineCommand = trailing
                )
            }

            // 2. Utterance starts directly with the callsign (e.g. "Nova, lock my phone" or just "Nova")
            val directStartPattern = Regex(
                pattern = "^($escapedVariant)(?:[\\s,.;:!?]+(.*))?$",
                option = RegexOption.IGNORE_CASE
            )
            val directMatch = directStartPattern.find(cleaned)
            if (directMatch != null) {
                val phrase = directMatch.groupValues[1].trim()
                val trailing = cleanInlineCommand(directMatch.groupValues.getOrNull(2).orEmpty())
                return WakeDetectionResult(
                    triggered = true,
                    matchedWakePhrase = phrase,
                    inlineCommand = trailing
                )
            }
        }

        return WakeDetectionResult(triggered = false)
    }

    private fun buildCallsignVariants(callsign: String): List<String> {
        val base = callsign.trim()
        val lower = base.lowercase()
        val aliases = PHONETIC_ALIASES[lower].orEmpty()
        return (listOf(base) + aliases)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    private fun cleanInlineCommand(raw: String): String =
        raw.trim().trimStart(',', '.', ':', ';', '-', '!', '?').trim()
}
