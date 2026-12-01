package com.example.services.automation

import java.util.Locale

/**
 * Strict, predefined 22-category command allowlist for Nova AI voice & chat routing.
 *
 * Security rule:
 * - Natural language or AI structured outputs may ONLY route onto these 22 explicit
 *   categories. Arbitrary shell execution, root escalation, or code evaluation is
 *   strictly impossible.
 */
enum class NovaCommandCategory(val wireId: String) {
    APP_LAUNCH("app_launch"),
    APP_SEARCH("app_search"),
    YOUTUBE_SEARCH("youtube_search"),
    YOUTUBE_PLAY("youtube_play"),
    CLICK_TEXT("click_text"),
    CLICK_RESOURCE_ID("click_resource_id"),
    TYPE_TEXT("type_text"),
    SCROLL_UP("scroll_up"),
    SCROLL_DOWN("scroll_down"),
    GO_BACK("go_back"),
    GO_HOME("go_home"),
    OPEN_RECENTS("open_recents"),
    READ_SCREEN("read_screen"),
    SCREEN_ANALYSIS("screen_analysis"),
    FLASHLIGHT("flashlight"),
    BRIGHTNESS("brightness"),
    VOLUME("volume"),
    WIFI_SETTINGS("wifi_settings"),
    BLUETOOTH_SETTINGS("bluetooth_settings"),
    DO_NOT_DISTURB("do_not_disturb"),
    SET_ALARM("set_alarm"),
    MAKE_CALL("make_call");

    companion object {
        fun fromWireId(raw: String?): NovaCommandCategory? {
            val normalized = raw?.trim()?.lowercase(Locale.US) ?: return null
            return entries.firstOrNull { it.wireId == normalized }
        }
    }
}

/**
 * Structured, validated command produced by [CommandRouter].
 */
data class RoutedCommand(
    val category: NovaCommandCategory,
    val rawUtterance: String,
    val target: String = "",
    val query: String = "",
    val textInput: String = "",
    val intValue: Int? = null,
    val secondIntValue: Int? = null,
    val booleanFlag: Boolean? = null,
    val requiresVisualCapture: Boolean = false,
    val requiresUserConfirmation: Boolean = false,
    val isSafeDirectAction: Boolean = true
)

sealed interface CommandRouteOutcome {
    data class Routed(val command: RoutedCommand) : CommandRouteOutcome
    data class Rejected(val reason: String) : CommandRouteOutcome
    data object ConversationalFallback : CommandRouteOutcome
}

/**
 * Modular, allowlisted natural-language Command Router supporting English, Hindi, and Hinglish
 * across all 22 Android automation & device control categories.
 *
 * Pure Kotlin (zero Android framework dependencies) so every category and security rule
 * is directly verifiable in JVM unit tests.
 */
object CommandRouter {

    private val DANGEROUS_INJECTION_PATTERNS = listOf(
        Regex("\\b(rm\\s+-rf|su\\b|sudo\\b|sh\\s+-c|bash\\s+-c|adb\\b|runtime\\.exec|eval\\(|factory\\s+reset|wipe\\s+data|format\\s+device|bypass\\s+pin|crack\\s+password)\\b", RegexOption.IGNORE_CASE),
        Regex("[;|&`$]")
    )

    private val KNOWN_APPS = listOf(
        "youtube", "instagram", "whatsapp", "chrome", "spotify", "telegram",
        "gmail", "maps", "google maps", "camera", "settings", "gallery",
        "photos", "clock", "alarm", "calculator", "calendar", "facebook",
        "snapchat", "netflix", "amazon", "flipkart", "phone", "dialer", "messages"
    )

    /**
     * Validates an explicit wire category + arguments (e.g. from Gemini structured output)
     * strictly against the 22-category allowlist.
     */
    fun validateStructured(
        categoryWireId: String,
        rawUtterance: String,
        target: String = "",
        query: String = "",
        textInput: String = "",
        intValue: Int? = null,
        secondIntValue: Int? = null,
        booleanFlag: Boolean? = null
    ): CommandRouteOutcome {
        if (containsDangerousInjection(rawUtterance) || containsDangerousInjection(target) || containsDangerousInjection(query)) {
            return CommandRouteOutcome.Rejected("Blocked for security: shell, root, or destructive reset commands are not allowed.")
        }
        val category = NovaCommandCategory.fromWireId(categoryWireId)
            ?: return CommandRouteOutcome.Rejected("Command category '$categoryWireId' is not in Nova's allowlist.")

        return CommandRouteOutcome.Routed(
            RoutedCommand(
                category = category,
                rawUtterance = rawUtterance.trim(),
                target = target.trim(),
                query = query.trim(),
                textInput = textInput.trim(),
                intValue = intValue,
                secondIntValue = secondIntValue,
                booleanFlag = booleanFlag,
                requiresVisualCapture = category == NovaCommandCategory.SCREEN_ANALYSIS,
                requiresUserConfirmation = category == NovaCommandCategory.MAKE_CALL,
                isSafeDirectAction = category != NovaCommandCategory.MAKE_CALL
            )
        )
    }

    /**
     * Parses and routes a spoken or typed natural-language utterance (Hindi / Hinglish / English)
     * into one of the 22 allowlisted [NovaCommandCategory] intents.
     */
    fun route(rawInput: String, callsign: String = "Nova"): CommandRouteOutcome {
        val cleaned = stripLeadingWakeWord(rawInput, callsign).trim()
        if (cleaned.isEmpty()) return CommandRouteOutcome.ConversationalFallback

        if (containsDangerousInjection(cleaned)) {
            return CommandRouteOutcome.Rejected(
                "Blocked for security: shell execution, root escalation, and destructive reset commands are prohibited."
            )
        }

        val lower = cleaned.lowercase(Locale.US)

        // 1. SCREEN_ANALYSIS (image/visual/button inspection in Hindi, Hinglish, or English)
        if (matchesScreenAnalysis(cleaned, lower)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(
                    category = NovaCommandCategory.SCREEN_ANALYSIS,
                    rawUtterance = cleaned,
                    query = cleaned,
                    requiresVisualCapture = true
                )
            )
        }

        // 2. READ_SCREEN (Accessibility-first text reading in Hindi, Hinglish, or English)
        if (matchesReadScreen(cleaned, lower)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(
                    category = NovaCommandCategory.READ_SCREEN,
                    rawUtterance = cleaned,
                    query = cleaned,
                    requiresVisualCapture = false
                )
            )
        }

        // 3. OPEN_RECENTS
        if (matchesOpenRecents(cleaned, lower)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.OPEN_RECENTS, rawUtterance = cleaned)
            )
        }

        // 4. GO_BACK & GO_HOME
        if (Regex("^(go\\s+back|back\\s+jao|peeche\\s+jao|piche\\s+jao|वापस\\s*जाओ|पीछे\\s*जाओ|back)$", RegexOption.IGNORE_CASE).matches(cleaned)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.GO_BACK, rawUtterance = cleaned)
            )
        }
        if (Regex("^(go\\s+home|home\\s+screen|home\\s+par\\s+jao|होम\\s*स्क्रीन|होम\\s*पर\\s*जाओ|home)$", RegexOption.IGNORE_CASE).matches(cleaned)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.GO_HOME, rawUtterance = cleaned)
            )
        }

        // 5. SCROLL_UP & SCROLL_DOWN
        if (Regex("\\b(scroll\\s+up|swipe\\s+up|upar\\s+scroll|upar\\s+karo|ऊपर\\s*स्क्रॉल)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.SCROLL_UP, rawUtterance = cleaned, target = "up")
            )
        }
        if (Regex("\\b(scroll\\s+down|swipe\\s+down|neeche\\s+scroll|niche\\s+scroll|neeche\\s+karo|नीचे\\s*स्क्रॉल)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.SCROLL_DOWN, rawUtterance = cleaned, target = "down")
            )
        }

        // 6. DO_NOT_DISTURB
        parseDoNotDisturb(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 7. SET_ALARM
        parseSetAlarm(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 8. FLASHLIGHT
        parseFlashlight(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 9. BRIGHTNESS
        parseBrightness(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 10. VOLUME
        parseVolume(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 11. WIFI_SETTINGS & BLUETOOTH_SETTINGS
        if (Regex("\\b(wi-?fi|वाई-?फाई|वाईफाई)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) &&
            Regex("\\b(on|off|toggle|open|settings|band|chalu|kholo|enable|disable|चालू|बंद|खोलो)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)
        ) {
            val enable = when {
                Regex("\\b(off|disable|band|बंद)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) -> false
                Regex("\\b(on|enable|chalu|चालू)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) -> true
                else -> null
            }
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.WIFI_SETTINGS, rawUtterance = cleaned, target = "wifi", booleanFlag = enable)
            )
        }
        if (Regex("\\b(bluetooth|ब्लूटूथ)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) &&
            Regex("\\b(on|off|toggle|open|settings|band|chalu|kholo|enable|disable|चालू|बंद|खोलो)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned)
        ) {
            val enable = when {
                Regex("\\b(off|disable|band|बंद)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) -> false
                Regex("\\b(on|enable|chalu|चालू)\\b", RegexOption.IGNORE_CASE).containsMatchIn(cleaned) -> true
                else -> null
            }
            return CommandRouteOutcome.Routed(
                RoutedCommand(category = NovaCommandCategory.BLUETOOTH_SETTINGS, rawUtterance = cleaned, target = "bluetooth", booleanFlag = enable)
            )
        }

        // 12. YOUTUBE_PLAY & YOUTUBE_SEARCH
        parseYouTubeCommand(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 13. CLICK_RESOURCE_ID
        val resIdMatch = Regex("(?:click|tap)\\s+(?:resource\\s+id|view\\s+id|id)\\s+([a-zA-Z0-9_.:/\\-]+)", RegexOption.IGNORE_CASE).find(cleaned)
        if (resIdMatch != null) {
            return CommandRouteOutcome.Routed(
                RoutedCommand(
                    category = NovaCommandCategory.CLICK_RESOURCE_ID,
                    rawUtterance = cleaned,
                    target = resIdMatch.groupValues[1].trim()
                )
            )
        }

        // 14. CLICK_TEXT
        parseClickText(cleaned)?.let { return CommandRouteOutcome.Routed(it) }

        // 15. TYPE_TEXT
        parseTypeText(cleaned)?.let { return CommandRouteOutcome.Routed(it) }

        // 16. MAKE_CALL
        parseMakeCall(cleaned)?.let { return CommandRouteOutcome.Routed(it) }

        // 17. APP_SEARCH (non-YouTube app search, e.g., "Instagram par Rahul Sharma ko search karo")
        parseAppSearch(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        // 18. APP_LAUNCH
        parseAppLaunch(cleaned, lower)?.let { return CommandRouteOutcome.Routed(it) }

        return CommandRouteOutcome.ConversationalFallback
    }

    private fun matchesScreenAnalysis(raw: String, lower: String): Boolean {
        val visualPatterns = listOf(
            "इस image में क्या लिखा है",
            "इस इमेज में क्या लिखा है",
            "image me kya likha hai",
            "image mein kya likha hai",
            "photo me kya likha hai",
            "is screen par kaun sa button hai",
            "इस screen पर कौन सा button है",
            "इस स्क्रीन पर कौन सा बटन है",
            "analyze my screen",
            "analyse my screen",
            "look at my screen",
            "what is in this image",
            "what buttons are on screen",
            "which button is on this screen",
            "read this image",
            "screenshot analyze"
        )
        return visualPatterns.any { raw.contains(it, ignoreCase = true) || lower.contains(it) }
    }

    private fun matchesReadScreen(raw: String, lower: String): Boolean {
        val readPatterns = listOf(
            "मेरी स्क्रीन पर क्या है",
            "स्क्रीन पर क्या है",
            "स्क्रीन पढ़ो",
            "meri screen par kya hai",
            "screen par kya hai",
            "screen pe kya hai",
            "screen padho",
            "read my screen",
            "read the screen",
            "read this screen",
            "what is on my screen",
            "what's on my screen",
            "whats on my screen",
            "copy screen text",
            "screen text copy"
        )
        return readPatterns.any { raw.contains(it, ignoreCase = true) || lower.contains(it) }
    }

    private fun matchesOpenRecents(raw: String, lower: String): Boolean {
        val patterns = listOf(
            "open recents",
            "recent apps",
            "recents kholo",
            "recent apps kholo",
            "show recent apps",
            "app switcher",
            "रीसेंट ऐप्स"
        )
        return patterns.any { raw.contains(it, ignoreCase = true) || lower.contains(it) }
    }

    private fun parseDoNotDisturb(raw: String, lower: String): RoutedCommand? {
        val mentionsDnd = lower.contains("do not disturb") ||
            Regex("\\bdnd\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower) ||
            raw.contains("डू नॉट डिस्टर्ब")
        if (!mentionsDnd) return null
        val enable = when {
            Regex("\\b(off|disable|band|stop|बंद)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> false
            Regex("\\b(on|enable|chalu|start|activate|चालू)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> true
            else -> true
        }
        return RoutedCommand(
            category = NovaCommandCategory.DO_NOT_DISTURB,
            rawUtterance = raw,
            target = if (enable) "on" else "off",
            booleanFlag = enable
        )
    }

    private fun parseSetAlarm(raw: String, lower: String): RoutedCommand? {
        val mentionsAlarm = lower.contains("alarm") || raw.contains("अलार्म")
        if (!mentionsAlarm) return null

        // Match 12h or 24h times: "6:30 am", "7 pm", "06:15", "subah 6 baje", "raat 10 baje"
        val timeRegex = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?|baje|बजे)?", RegexOption.IGNORE_CASE)
        val match = timeRegex.find(raw)
        var hour = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        val minute = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        val meridiem = match?.groupValues?.getOrNull(3)?.lowercase(Locale.US).orEmpty()

        if (hour != null) {
            val isEveningHint = lower.contains("pm") || lower.contains("p.m") ||
                lower.contains("shaam") || lower.contains("sham") || lower.contains("raat") ||
                raw.contains("शाम") || raw.contains("रात") || lower.contains("evening") || lower.contains("night")
            val isMorningHint = lower.contains("am") || lower.contains("a.m") ||
                lower.contains("subah") || raw.contains("सुबह") || lower.contains("morning")

            hour = when {
                (meridiem.startsWith("p") || isEveningHint) && hour in 1..11 -> hour + 12
                (meridiem.startsWith("a") || isMorningHint) && hour == 12 -> 0
                else -> hour
            }.coerceIn(0, 23)
        }

        val label = Regex("(?:for|label|named|message)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        return RoutedCommand(
            category = NovaCommandCategory.SET_ALARM,
            rawUtterance = raw,
            target = label.ifBlank { "Nova Alarm" },
            intValue = hour,
            secondIntValue = minute.coerceIn(0, 59)
        )
    }

    private fun parseFlashlight(raw: String, lower: String): RoutedCommand? {
        val mentionsTorch = lower.contains("flashlight") || lower.contains("torch") || raw.contains("टॉर्च") || raw.contains("फ्लैशलाइट")
        if (!mentionsTorch) return null
        val enable = when {
            Regex("\\b(off|band|disable|बंद)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> false
            Regex("\\b(on|chalu|enable|jala|चालू)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> true
            else -> null
        }
        return RoutedCommand(
            category = NovaCommandCategory.FLASHLIGHT,
            rawUtterance = raw,
            target = when (enable) {
                true -> "on"
                false -> "off"
                null -> "toggle"
            },
            booleanFlag = enable
        )
    }

    private fun parseBrightness(raw: String, lower: String): RoutedCommand? {
        if (!lower.contains("brightness") && !raw.contains("ब्राइटनेस")) return null
        val pct = Regex("(\\d{1,3})\\s*%?").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val resolved = when {
            pct != null -> pct.coerceIn(0, 100)
            lower.contains("max") || lower.contains("full") -> 100
            lower.contains("min") || lower.contains("low") || lower.contains("kam") -> 20
            lower.contains("half") || lower.contains("medium") -> 50
            lower.contains("high") || lower.contains("badha") || lower.contains("increase") -> 80
            else -> null
        }
        return RoutedCommand(
            category = NovaCommandCategory.BRIGHTNESS,
            rawUtterance = raw,
            target = "brightness",
            intValue = resolved
        )
    }

    private fun parseVolume(raw: String, lower: String): RoutedCommand? {
        if (!lower.contains("volume") && !lower.contains("awaz") && !lower.contains("aawaz") && !raw.contains("वॉल्यूम") && !raw.contains("आवाज")) {
            return null
        }
        val pct = Regex("(\\d{1,3})\\s*%?").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val direction = when {
            Regex("\\b(mute|silent|chup|बंद)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> "mute"
            Regex("\\b(up|increase|raise|louder|badha|tez|ज्यादा|बढ़ा)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> "up"
            Regex("\\b(down|decrease|lower|quieter|kam|कम)\\b", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> "down"
            else -> ""
        }
        return RoutedCommand(
            category = NovaCommandCategory.VOLUME,
            rawUtterance = raw,
            target = direction,
            intValue = pct?.coerceIn(0, 100)
        )
    }

    private fun parseYouTubeCommand(raw: String, lower: String): RoutedCommand? {
        // Explicit "first/second/third video play/chalao"
        val ordinalMatch = Regex("\\b(first|1st|pehla|pehle|second|2nd|doosra|dusra|third|3rd|teesra)\\s+video\\b", RegexOption.IGNORE_CASE).find(lower)
        if (ordinalMatch != null) {
            val index = when (ordinalMatch.groupValues[1].lowercase(Locale.US)) {
                "second", "2nd", "doosra", "dusra" -> 2
                "third", "3rd", "teesra" -> 3
                else -> 1
            }
            return RoutedCommand(
                category = NovaCommandCategory.YOUTUBE_PLAY,
                rawUtterance = raw,
                target = "youtube",
                intValue = index
            )
        }

        if (!lower.contains("youtube") && !raw.contains("यूट्यूब")) return null

        // YouTube search & play vs search only
        val playPatterns = listOf(
            Regex("(?:play|chalao|chala\\s+do)\\s+(.+?)\\s+(?:on|in|par|pe)\\s+youtube", RegexOption.IGNORE_CASE),
            Regex("youtube\\s+(?:par|pe|mein|me|on)?\\s*(.+?)\\s+(?:play\\s+karo|chalao|chala\\s+do)", RegexOption.IGNORE_CASE)
        )
        for (p in playPatterns) {
            val m = p.find(raw)
            if (m != null && m.groupValues[1].isNotBlank()) {
                return RoutedCommand(
                    category = NovaCommandCategory.YOUTUBE_PLAY,
                    rawUtterance = raw,
                    target = "youtube",
                    query = m.groupValues[1].trim()
                )
            }
        }

        val searchPatterns = listOf(
            Regex("youtube\\s+(?:par|pe|mein|me|on)?\\s*(.+?)\\s+(?:search\\s+karo|search\\s+karke|dhundo|khojo)", RegexOption.IGNORE_CASE),
            Regex("(?:search|find)\\s+(.+?)\\s+(?:on|in)\\s+youtube", RegexOption.IGNORE_CASE),
            Regex("youtube\\s+search\\s+(.+)", RegexOption.IGNORE_CASE)
        )
        for (p in searchPatterns) {
            val m = p.find(raw)
            if (m != null && m.groupValues[1].isNotBlank()) {
                return RoutedCommand(
                    category = NovaCommandCategory.YOUTUBE_SEARCH,
                    rawUtterance = raw,
                    target = "youtube",
                    query = m.groupValues[1].trim()
                )
            }
        }
        return null
    }

    private fun parseClickText(raw: String): RoutedCommand? {
        val patterns = listOf(
            Regex("^(?:click|tap|press)\\s+(?:on\\s+)?[\"']?(.+?)[\"']?$", RegexOption.IGNORE_CASE),
            Regex("^(.+?)\\s+(?:par\\s+click\\s+karo|pe\\s+click\\s+karo|ko\\s+tap\\s+karo|button\\s+dabao)$", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(raw)
            if (m != null) {
                val target = m.groupValues[1].trim()
                if (target.isNotBlank() && !target.lowercase(Locale.US).startsWith("resource id") && !target.lowercase(Locale.US).startsWith("id ")) {
                    return RoutedCommand(
                        category = NovaCommandCategory.CLICK_TEXT,
                        rawUtterance = raw,
                        target = target
                    )
                }
            }
        }
        return null
    }

    private fun parseTypeText(raw: String): RoutedCommand? {
        val patterns = listOf(
            Regex("^(?:type|enter|write|likho)\\s+[\"']?(.+?)[\"']?$", RegexOption.IGNORE_CASE),
            Regex("^[\"']?(.+?)[\"']?\\s+(?:type\\s+karo|likh\\s+do|likho)$", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(raw)
            if (m != null && m.groupValues[1].isNotBlank()) {
                return RoutedCommand(
                    category = NovaCommandCategory.TYPE_TEXT,
                    rawUtterance = raw,
                    textInput = m.groupValues[1].trim()
                )
            }
        }
        return null
    }

    private fun parseMakeCall(raw: String): RoutedCommand? {
        val patterns = listOf(
            Regex("^(?:call|dial|phone\\s+karo)\\s+(.+)$", RegexOption.IGNORE_CASE),
            Regex("^(.+?)\\s+(?:ko\\s+call\\s+karo|ko\\s+phone\\s+karo|को\\s+कॉल\\s+करो)$", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            val m = p.find(raw)
            if (m != null && m.groupValues[1].isNotBlank()) {
                return RoutedCommand(
                    category = NovaCommandCategory.MAKE_CALL,
                    rawUtterance = raw,
                    target = m.groupValues[1].trim(),
                    requiresUserConfirmation = true,
                    isSafeDirectAction = false
                )
            }
        }
        return null
    }

    private fun parseAppSearch(raw: String, lower: String): RoutedCommand? {
        for (app in KNOWN_APPS.filter { it != "youtube" }) {
            if (!lower.contains(app)) continue
            val patterns = listOf(
                Regex("$app\\s+(?:par|pe|mein|me|on)?\\s*(.+?)\\s+(?:ko\\s+)?(?:search\\s+karo|search|dhundo|find)", RegexOption.IGNORE_CASE),
                Regex("(?:search|find)\\s+(.+?)\\s+(?:on|in)\\s+$app", RegexOption.IGNORE_CASE)
            )
            for (p in patterns) {
                val m = p.find(raw)
                if (m != null && m.groupValues[1].isNotBlank()) {
                    return RoutedCommand(
                        category = NovaCommandCategory.APP_SEARCH,
                        rawUtterance = raw,
                        target = app,
                        query = m.groupValues[1].trim()
                    )
                }
            }
        }
        return null
    }

    private fun parseAppLaunch(raw: String, lower: String): RoutedCommand? {
        val openEnglish = Regex("^(?:open|launch|start)\\s+([a-zA-Z0-9 ._+\\-]{2,40})$", RegexOption.IGNORE_CASE).find(raw)
        if (openEnglish != null) {
            val target = openEnglish.groupValues[1].trim()
            if (!target.lowercase(Locale.US).contains("settings") && !target.lowercase(Locale.US).contains("recents")) {
                return RoutedCommand(
                    category = NovaCommandCategory.APP_LAUNCH,
                    rawUtterance = raw,
                    target = target
                )
            }
        }
        val openHindi = Regex("^([a-zA-Z0-9 ._+\\-]{2,40})\\s+(?:kholo|khol\\s+do|open\\s+karo|खोलो)$", RegexOption.IGNORE_CASE).find(raw)
        if (openHindi != null) {
            val target = openHindi.groupValues[1].trim()
            if (!target.lowercase(Locale.US).contains("settings") && !target.lowercase(Locale.US).contains("recents")) {
                return RoutedCommand(
                    category = NovaCommandCategory.APP_LAUNCH,
                    rawUtterance = raw,
                    target = target
                )
            }
        }
        return null
    }

    private fun stripLeadingWakeWord(input: String, callsign: String): String {
        val escaped = Regex.escape(callsign.trim().ifBlank { "Nova" })
        return input.replace(
            Regex("^(?:hey|ok|okay|hi|hello|yo)?\\s*$escaped[,:!?\\s]+", RegexOption.IGNORE_CASE),
            ""
        ).trim()
    }

    private fun containsDangerousInjection(text: String): Boolean =
        DANGEROUS_INJECTION_PATTERNS.any { it.containsMatchIn(text) }
}
