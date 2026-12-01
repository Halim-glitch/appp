package com.example.services.automation

import com.example.services.device.ScreenUiTreeSnapshot
import java.util.Locale

/**
 * Deterministic, low-latency natural language planner for Hindi, Hinglish, and English
 * Android UI automation commands.
 *
 * Converts multi-step and context-aware voice commands into structured [AutomationPlan]s
 * executed via an Observe -> Plan -> Act -> Verify -> Continue loop.
 *
 * Returns `null` for general conversation or open-ended requests so they pass through cleanly
 * to Gemini's full 33-tool function-calling agent.
 */
object NaturalLanguageAutomationPlanner {

    private val PRONOUN_MARKERS = listOf(
        "isko", "is ko", "usko", "us ko", "ye profile", "is profile", "is account",
        "is video", "is post", "is reel", "is channel", "agla video", "next reel",
        "this profile", "this account", "this video", "this post", "this reel", "this channel",
        "follow him", "follow her", "follow them", "like it", "like this", "subscribe to it"
    )

    private val HIGH_IMPACT_DESTRUCTIVE_PATTERNS = listOf(
        Regex("(?i)\\b(delete\\s+(my\\s+)?account|account\\s+delete|deactivate\\s+account|factory\\s+reset|wipe\\s+(phone|data|everything)|erase\\s+all|delete\\s+all|sab\\s+delete|sab\\s+kuch\\s+delete|permanently\\s+delete|hamesha\\s+ke\\s+liye\\s+delete)\\b")
    )

    fun plan(
        rawCommand: String,
        callsign: String = "Nova",
        contextTracker: ActionContextTracker = ActionContextTracker.GLOBAL,
        liveSnapshot: ScreenUiTreeSnapshot? = null
    ): AutomationPlan? {
        val cleaned = stripWakeAndPoliteness(rawCommand, callsign)
        if (cleaned.isBlank()) return null
        val lower = cleaned.lowercase(Locale.US)

        // Update context with live screen before planning
        if (liveSnapshot != null) {
            val analysis = ScreenUnderstandingEngine.analyze(liveSnapshot)
            contextTracker.syncWithObservedScreen(liveSnapshot, analysis)
        }
        val resolvedRef = contextTracker.resolveReference(cleaned, liveSnapshot)

        // 1. Safe Delete / Uninstall / Irreversible Safeguard Commands
        planDestructiveOrUninstall(cleaned, lower, resolvedRef)?.let { return it }

        // 2. Settings + Connectivity Multi-Step ("Settings kholo aur Bluetooth band karo")
        planSettingsCombo(cleaned, lower)?.let { return it }

        // 3. Instagram Multi-Step & Context-Aware Commands
        planInstagram(cleaned, lower, resolvedRef)?.let { return it }

        // 4. YouTube Multi-Step & Context-Aware Commands
        planYouTube(cleaned, lower, resolvedRef)?.let { return it }

        // 5. Context-Aware Follow-ups ("Ab isko like karo", "Isko follow karo", "Agla video kholo")
        planContextualFollowUp(cleaned, lower, resolvedRef)?.let { return it }

        // 6. Generic Hindi/English App Open ("Instagram kholo", "YouTube kholo")
        planDirectAppOpen(cleaned, lower)?.let { return it }

        return null
    }

    private fun planDestructiveOrUninstall(
        cleaned: String,
        lower: String,
        ref: ResolvedContextReference
    ): AutomationPlan.DestructiveWorkflow? {
        val isIrreversible = HIGH_IMPACT_DESTRUCTIVE_PATTERNS.any { it.containsMatchIn(lower) }
        val explicitlyConfirmed = Regex("(?i)\\b(confirm|confirmed|haan\\s+delete|yes\\s+delete|pakka)\\b").containsMatchIn(lower)

        if (isIrreversible) {
            return AutomationPlan.DestructiveWorkflow(
                rawCommand = cleaned,
                targetKind = DestructiveTargetKind.ACCOUNT_OR_BULK_DATA,
                targetName = cleaned,
                isIrreversibleHighImpact = true,
                explicitUserConfirmed = explicitlyConfirmed
            )
        }

        // App uninstall process ("Is app ko uninstall karne ka process kholo", "Uninstall <App>")
        if (lower.contains("uninstall")) {
            val namedApp = Regex("(?i)uninstall\\s+([a-z0-9][a-z0-9 .+_-]{1,32})").find(cleaned)
                ?.groupValues?.getOrNull(1)
                ?.replace(Regex("(?i)\\b(app|karo|karna|ka|process|kholo)\\b"), "")
                ?.trim()
                ?.takeIf { it.isNotBlank() && it.lowercase(Locale.US) !in setOf("karne", "ka", "process") }
            val targetApp = namedApp ?: ref.appName.ifBlank { ref.appPackage }
            return AutomationPlan.DestructiveWorkflow(
                rawCommand = cleaned,
                targetKind = DestructiveTargetKind.APP_UNINSTALL,
                targetName = targetApp.ifBlank { "current app" },
                isIrreversibleHighImpact = false,
                explicitUserConfirmed = explicitlyConfirmed,
                progressHintEn = "Opening Android uninstall flow…",
                progressHintHi = "ऐप अनइंस्टॉल प्रोसेस खोल रहा हूँ…",
                progressHintHinglish = "App uninstall process khol raha hoon…"
            )
        }

        // Targeted reversible delete ("Is file ko delete karo", "Ye photo delete karo", "Is message ko delete karo")
        if (Regex("(?i)\\b(delete|hatao|mita\\s*do)\\b").containsMatchIn(lower)) {
            val targetKind = when {
                lower.contains("photo") || lower.contains("image") || lower.contains("picture") || lower.contains("pic") ->
                    DestructiveTargetKind.PHOTO
                lower.contains("message") || lower.contains("chat") || lower.contains("msg") ->
                    DestructiveTargetKind.MESSAGE
                lower.contains("file") || lower.contains("document") || lower.contains("pdf") ->
                    DestructiveTargetKind.FILE
                else -> null
            } ?: return null

            val targetName = ref.entityLabel?.takeIf { it.isNotBlank() } ?: targetKind.name.lowercase(Locale.US)
            return AutomationPlan.DestructiveWorkflow(
                rawCommand = cleaned,
                targetKind = targetKind,
                targetName = targetName,
                isIrreversibleHighImpact = false,
                explicitUserConfirmed = explicitlyConfirmed,
                progressHintEn = "Verifying target before deleting…",
                progressHintHi = "डिलीट करने से पहले जांच रहा हूँ…",
                progressHintHinglish = "Delete karne se pehle target verify kar raha hoon…"
            )
        }

        return null
    }

    private fun planSettingsCombo(cleaned: String, lower: String): AutomationPlan.GenericSteps? {
        val mentionsSettings = lower.contains("settings") || lower.contains("setting")
        val hasConnector = lower.contains(" aur ") || lower.contains(" and ") || lower.contains(" then ")
        if (!mentionsSettings || !hasConnector) return null

        val settingTarget = when {
            lower.contains("bluetooth") -> "bluetooth"
            lower.contains("wi-fi") || lower.contains("wifi") -> "wifi"
            lower.contains("airplane") || lower.contains("flight") -> "airplane_mode"
            lower.contains("dark mode") -> "dark_mode"
            lower.contains("mobile data") -> "mobile_network"
            else -> return null
        }

        val desiredState = when {
            Regex("\\b(off|band|disable|close)\\b").containsMatchIn(lower) -> "off"
            Regex("\\b(on|chalu|enable|start)\\b").containsMatchIn(lower) -> "on"
            else -> "toggle"
        }

        return AutomationPlan.GenericSteps(
            rawCommand = cleaned,
            steps = listOf(
                AutomationActionSpec(
                    actionType = AutomationActionType.TOGGLE_SETTING,
                    targetDescription = "$settingTarget ($desiredState)",
                    targetAppName = "Settings",
                    targetAppPackage = "com.android.settings",
                    queryOrText = settingTarget,
                    secondaryValue = desiredState,
                    executionMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                    verificationCondition = VerificationCondition.ForegroundPackageMatches(listOf("settings"))
                )
            ),
            progressHintEn = "Opening ${settingTarget.replace('_', ' ')} settings…",
            progressHintHi = "${settingTarget.replace('_', ' ')} सेटिंग्स खोल रहा हूँ…",
            progressHintHinglish = "${settingTarget.replace('_', ' ')} settings khol raha hoon…"
        )
    }

    private fun planInstagram(
        cleaned: String,
        lower: String,
        ref: ResolvedContextReference
    ): AutomationPlan.InstagramWorkflow? {
        val mentionsInstagram = lower.contains("instagram") || lower.contains("insta")
        val onInstagram = ref.appPackage.contains("instagram", ignoreCase = true) ||
            ref.appName.equals("Instagram", ignoreCase = true)

        val asksFollow = Regex("\\b(follow)\\b").containsMatchIn(lower) && !Regex("\\b(unfollow|followers)\\b").containsMatchIn(lower)
        val asksUnfollow = Regex("\\b(unfollow)\\b").containsMatchIn(lower)
        val asksFollowers = Regex("\\b(followers|follower)\\b").containsMatchIn(lower)
        val asksLikePost = (lower.contains("post") || lower.contains("reel") || onInstagram) &&
            Regex("\\b(like)\\b").containsMatchIn(lower) && !lower.contains("unlike")
        val asksPlayReel = lower.contains("reel") && Regex("\\b(play|chalao|open|kholo)\\b").containsMatchIn(lower) &&
            !Regex("\\b(next|agla|agli)\\b").containsMatchIn(lower)
        val asksNextReel = lower.contains("reel") && Regex("\\b(next|agla|agli|skip)\\b").containsMatchIn(lower)
        val asksOwnProfile = Regex("(?i)\\b(profile\\s+par\\s+jao|my\\s+profile|open\\s+profile|meri\\s+profile|apni\\s+profile)\\b").containsMatchIn(lower)
        val asksSearch = Regex("\\b(search|dhund|dhoond|find|daalo|dalo|type)\\b").containsMatchIn(lower)

        if (!mentionsInstagram && !onInstagram && !asksFollow && !asksUnfollow && !asksFollowers && !asksPlayReel && !asksNextReel && !asksOwnProfile) {
            return null
        }

        // Don't hijack YouTube commands when YouTube is explicitly named
        if (lower.contains("youtube") || lower.contains("yt ")) return null

        val extractedQuery = if (asksSearch) extractSearchTarget(cleaned, appKeyword = "instagram") else null

        val followDirective = when {
            asksUnfollow -> FollowDirective.UNFOLLOW
            asksFollow -> FollowDirective.FOLLOW
            else -> FollowDirective.NONE
        }

        // Pure "Instagram kholo"
        val isOnlyOpen = mentionsInstagram &&
            extractedQuery.isNullOrBlank() &&
            followDirective == FollowDirective.NONE &&
            !asksFollowers && !asksLikePost && !asksPlayReel && !asksNextReel && !asksOwnProfile

        if (isOnlyOpen) {
            return AutomationPlan.InstagramWorkflow(
                rawCommand = cleaned,
                openAppFirst = true,
                progressHintEn = "Opening Instagram.",
                progressHintHi = "इंस्टाग्राम खोल रहा हूँ।",
                progressHintHinglish = "Instagram khol raha hoon."
            )
        }

        // If user mentions search/follow/unfollow/followers/reel/like on Instagram
        if (mentionsInstagram || onInstagram || asksFollow || asksUnfollow || asksFollowers || asksPlayReel || asksNextReel || asksOwnProfile) {
            val targetName = extractedQuery ?: ref.entityLabel
            val openFirst = mentionsInstagram || !onInstagram
            return AutomationPlan.InstagramWorkflow(
                rawCommand = cleaned,
                openAppFirst = openFirst,
                searchQuery = extractedQuery,
                openFollowers = asksFollowers,
                openOwnProfile = asksOwnProfile && extractedQuery.isNullOrBlank(),
                followAction = followDirective,
                likeCurrentContent = asksLikePost,
                playReel = asksPlayReel,
                nextReel = asksNextReel,
                preferredUsernameHint = targetName?.takeIf { it.contains("_") || it.contains(".") },
                progressHintEn = when {
                    !extractedQuery.isNullOrBlank() && followDirective == FollowDirective.FOLLOW ->
                        "Searching $extractedQuery on Instagram to follow."
                    !extractedQuery.isNullOrBlank() -> "Searching $extractedQuery on Instagram."
                    followDirective == FollowDirective.FOLLOW -> "Following profile."
                    followDirective == FollowDirective.UNFOLLOW -> "Unfollowing account."
                    asksNextReel -> "Switching to the next reel."
                    else -> "Working in Instagram."
                },
                progressHintHi = when {
                    !extractedQuery.isNullOrBlank() -> "इंस्टाग्राम पर $extractedQuery सर्च कर रहा हूँ।"
                    followDirective == FollowDirective.FOLLOW -> "प्रोफ़ाइल फॉलो कर रहा हूँ।"
                    else -> "इंस्टाग्राम पर काम कर रहा हूँ।"
                },
                progressHintHinglish = when {
                    !extractedQuery.isNullOrBlank() -> "$extractedQuery search kar raha hoon."
                    followDirective == FollowDirective.FOLLOW -> "Profile follow kar raha hoon."
                    followDirective == FollowDirective.UNFOLLOW -> "Account unfollow kar raha hoon."
                    asksNextReel -> "Next reel chala raha hoon."
                    else -> "Instagram par action kar raha hoon."
                }
            )
        }

        return null
    }

    private fun planYouTube(
        cleaned: String,
        lower: String,
        ref: ResolvedContextReference
    ): AutomationPlan.YouTubeWorkflow? {
        val mentionsYouTube = lower.contains("youtube") || lower.contains("you tube")
        val onYouTube = ref.appPackage.contains("youtube", ignoreCase = true) ||
            ref.appName.equals("YouTube", ignoreCase = true)
        val mentionsVideoOrChannel = lower.contains("video") || lower.contains("episode") ||
            lower.contains("channel") || lower.contains("subscribe") ||
            lower.contains("full screen") || lower.contains("fullscreen")

        if (!mentionsYouTube && !onYouTube && !mentionsVideoOrChannel) return null
        if (lower.contains("instagram") || lower.contains("insta")) return null

        val seekSeconds = extractSeekTimestampSeconds(lower)
        val asksFullscreen = lower.contains("full screen") || lower.contains("fullscreen")
        val asksNextVideo = Regex("\\b(next|agla|agli|doosra\\s+nahi)\\b").containsMatchIn(lower) &&
            (lower.contains("video") || onYouTube) && !lower.contains("result")
        val resultIndex = extractResultOrdinal(lower)
        val asksLike = Regex("\\b(like)\\b").containsMatchIn(lower) && !lower.contains("unlike")
        val asksSubscribe = Regex("\\b(subscribe)\\b").containsMatchIn(lower) && !lower.contains("unsubscribe")

        val mediaDirective = when {
            Regex("\\b(pause|rok|roko)\\b").containsMatchIn(lower) -> MediaDirective.PAUSE
            Regex("\\b(resume|continue|wapas\\s+chalao|phir\\s+se\\s+chalao)\\b").containsMatchIn(lower) -> MediaDirective.RESUME
            Regex("\\b(play|chalao|start)\\b").containsMatchIn(lower) -> MediaDirective.PLAY
            else -> MediaDirective.NONE
        }

        val hasSearchIntent = Regex("\\b(search|episode|dhund|dhoond|find)\\b").containsMatchIn(lower) ||
            (mentionsYouTube && mediaDirective == MediaDirective.PLAY && !lower.contains("is video"))

        val searchQuery = if (hasSearchIntent && resultIndex == 1 && !lower.contains("is video") && !lower.contains("this video")) {
            extractSearchTarget(cleaned, appKeyword = "youtube")
        } else {
            null
        }

        val autoPlay = (!searchQuery.isNullOrBlank() && (mediaDirective == MediaDirective.PLAY || lower.contains("chalao") || lower.contains("play") || asksLike || asksSubscribe)) ||
            resultIndex > 1

        // Pure "YouTube kholo"
        val isOnlyOpen = mentionsYouTube &&
            searchQuery.isNullOrBlank() &&
            !autoPlay &&
            mediaDirective == MediaDirective.NONE &&
            !asksLike && !asksSubscribe && !asksFullscreen && seekSeconds == null && !asksNextVideo

        if (isOnlyOpen) {
            return AutomationPlan.YouTubeWorkflow(
                rawCommand = cleaned,
                openAppFirst = true,
                progressHintEn = "Opening YouTube.",
                progressHintHi = "यूट्यूब खोल रहा हूँ।",
                progressHintHinglish = "YouTube khol raha hoon."
            )
        }

        val hasConcreteYouTubeAction = !searchQuery.isNullOrBlank() ||
            autoPlay ||
            resultIndex > 1 ||
            mediaDirective != MediaDirective.NONE ||
            asksLike ||
            asksSubscribe ||
            asksFullscreen ||
            seekSeconds != null ||
            asksNextVideo

        if (!hasConcreteYouTubeAction) return null

        val needsLaunch = mentionsYouTube || (!onYouTube && !searchQuery.isNullOrBlank())

        return AutomationPlan.YouTubeWorkflow(
            rawCommand = cleaned,
            openAppFirst = needsLaunch,
            searchQuery = searchQuery,
            autoPlay = autoPlay,
            resultIndex = resultIndex,
            playbackControl = if (!searchQuery.isNullOrBlank()) MediaDirective.NONE else mediaDirective,
            likeVideo = asksLike,
            subscribeChannel = asksSubscribe,
            enterFullscreen = asksFullscreen,
            seekToSeconds = seekSeconds,
            nextVideo = asksNextVideo,
            progressHintEn = when {
                !searchQuery.isNullOrBlank() -> "Searching $searchQuery on YouTube."
                asksSubscribe -> "Checking subscription status."
                asksLike -> "Liking the video."
                seekSeconds != null -> "Seeking video."
                else -> "Updating YouTube playback."
            },
            progressHintHi = when {
                !searchQuery.isNullOrBlank() -> "यूट्यूब पर $searchQuery सर्च कर रहा हूँ।"
                asksSubscribe -> "चैनल सब्सक्राइब कर रहा हूँ।"
                asksLike -> "वीडियो लाइक कर रहा हूँ।"
                else -> "यूट्यूब पर काम कर रहा हूँ।"
            },
            progressHintHinglish = when {
                !searchQuery.isNullOrBlank() -> "YouTube par $searchQuery search kar raha hoon."
                asksSubscribe -> "Channel subscribe kar raha hoon."
                asksLike -> "Video like kar raha hoon."
                seekSeconds != null -> "Video seek kar raha hoon."
                else -> "YouTube par action kar raha hoon."
            }
        )
    }

    private fun planContextualFollowUp(
        cleaned: String,
        lower: String,
        ref: ResolvedContextReference
    ): AutomationPlan? {
        val hasPronoun = PRONOUN_MARKERS.any { lower.contains(it) }
        if (!hasPronoun && ref.appPackage.isBlank()) return null

        if (Regex("\\b(like)\\b").containsMatchIn(lower) && !lower.contains("unlike")) {
            return if (ref.appPackage.contains("youtube", ignoreCase = true) || ref.entityKind == "video") {
                AutomationPlan.YouTubeWorkflow(rawCommand = cleaned, likeVideo = true)
            } else {
                AutomationPlan.InstagramWorkflow(rawCommand = cleaned, likeCurrentContent = true)
            }
        }

        if (Regex("\\b(next|agla|agli)\\b").containsMatchIn(lower)) {
            return if (ref.appPackage.contains("youtube", ignoreCase = true)) {
                AutomationPlan.YouTubeWorkflow(rawCommand = cleaned, nextVideo = true)
            } else {
                AutomationPlan.InstagramWorkflow(rawCommand = cleaned, nextReel = true)
            }
        }

        return null
    }

    private fun planDirectAppOpen(cleaned: String, lower: String): AutomationPlan.GenericSteps? {
        // Matches "<app> kholo" / "<app> open karo" (Hindi/Hinglish single-step app launch)
        val hindiOpen = Regex("^([a-z0-9][a-z0-9 .+_-]{1,30})\\s+(?:kholo|khol\\s+do|open\\s+karo|chalu\\s+karo)$").find(lower)
            ?: return null
        val appCandidate = hindiOpen.groupValues[1].trim()
        if (appCandidate in setOf("is", "ye", "us", "video", "profile", "post", "reel", "file", "photo")) {
            return null
        }
        val displayApp = appCandidate.replaceFirstChar { it.uppercase() }
        return AutomationPlan.GenericSteps(
            rawCommand = cleaned,
            steps = listOf(
                AutomationActionSpec(
                    actionType = AutomationActionType.OPEN_APP,
                    targetDescription = displayApp,
                    targetAppName = displayApp,
                    executionMethod = AutomationExecutionMethod.INTENT_LAUNCH
                )
            ),
            progressHintEn = "Opening $displayApp.",
            progressHintHi = "$displayApp खोल रहा हूँ।",
            progressHintHinglish = "$displayApp khol raha hoon."
        )
    }

    /**
     * Extracts the clean search query from English, Hindi, or Hinglish commands such as:
     * - "Instagram kholo, Rahul Sharma ko search karo aur follow karo" -> "Rahul Sharma"
     * - "Instagram par Rahul Sharma ko search karo" -> "Rahul Sharma"
     * - "YouTube kholo, CID ka episode 100 search karo aur chalao" -> "CID episode 100"
     * - "CID ka latest episode search karke chalao" -> "CID latest episode"
     * - "Search mein techburner daalo" -> "techburner"
     */
    internal fun extractSearchTarget(raw: String, appKeyword: String): String? {
        var text = raw.trim()
        // Strip leading "Instagram kholo," / "YouTube kholo aur" / "Open YouTube and"
        text = text.replace(
            Regex("(?i)^(?:open\\s+|launch\\s+)?(?:instagram|insta|youtube|you\\s+tube)\\s*(?:kholo|khol\\s*do|open\\s+karo)?\\s*(?:,|aur|and|par|pe|mein|me|on)?\\s*"),
            ""
        )
        // Strip trailing chained verbs ("aur follow karo", "aur video ko like karo", "aur chalao", "and subscribe")
        text = text.replace(
            Regex("(?i)(?:,|\\s+aur\\s+|\\s+and\\s+|\\s+then\\s+|\\s+phir\\s+).*(?:follow|unfollow|like|subscribe|chalao|play|kholo).*$"),
            ""
        )
        // Strip "search mein ... daalo" wrapper
        val searchMein = Regex("(?i)search\\s+(?:mein|me|box\\s+mein)\\s+(?:ye\\s+|username\\s+)?(.+?)\\s+(?:daalo|dalo|likho|type\\s+karo|enter\\s+karo)$").find(text)
        if (searchMein != null) {
            return searchMein.groupValues[1].trim().takeIf { it.length >= 2 }
        }
        // Strip common Hindi/English search verb phrases
        text = text.replace(
            Regex("(?i)\\b(?:ko\\s+search\\s+karke\\s+chalao|search\\s+karke\\s+chalao|search\\s+karo|ko\\s+search\\s+karo|search\\s+kar\\s+do|ko\\s+dhundho|ko\\s+dhoondo|ko\\s+find\\s+karo|chalao|chala\\s+do|play\\s+karo|play\\s+it|kholo)\\b"),
            ""
        )
        text = text.replace(
            Regex("(?i)^(?:search\\s+for\\s+|search\\s+|find\\s+|play\\s+|on\\s+$appKeyword\\s+|$appKeyword\\s+par\\s+|$appKeyword\\s+pe\\s+)"),
            ""
        )
        // Clean Hinglish possessives like "CID ka episode 100" -> "CID episode 100"
        text = text.replace(Regex("(?i)\\b(ka|ki|ke|ko)\\b"), " ")
        text = text.replace(Regex("[,.;:!?]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return text.takeIf { it.length >= 2 && it.lowercase(Locale.US) !in setOf("video", "profile", "account", "channel", "username") }
    }

    internal fun extractSeekTimestampSeconds(lower: String): Int? {
        // Matches "10 minute par le jao", "seek to 2 minutes 30 seconds", "1:45 par le jao"
        val colonMatch = Regex("\\b(\\d{1,2}):(\\d{2})\\b").find(lower)
        if (colonMatch != null) {
            val mins = colonMatch.groupValues[1].toIntOrNull() ?: 0
            val secs = colonMatch.groupValues[2].toIntOrNull() ?: 0
            return (mins * 60) + secs
        }
        val minMatch = Regex("\\b(\\d{1,3})\\s*(?:minute|minutes|min|mins|minat)\\b").find(lower)
        val secMatch = Regex("\\b(\\d{1,3})\\s*(?:second|seconds|sec|secs)\\b").find(lower)
        if (minMatch != null || secMatch != null) {
            val mins = minMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val secs = secMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val total = (mins * 60) + secs
            if (total > 0) return total
        }
        return null
    }

    internal fun extractResultOrdinal(lower: String): Int {
        return when {
            Regex("\\b(2nd|second|doosra|dusra|dusri|doosri)\\b").containsMatchIn(lower) -> 2
            Regex("\\b(3rd|third|teesra|tisra|teesri)\\b").containsMatchIn(lower) -> 3
            Regex("\\b(4th|fourth|chautha)\\b").containsMatchIn(lower) -> 4
            Regex("\\b(5th|fifth|panchwa|paanchwa)\\b").containsMatchIn(lower) -> 5
            else -> 1
        }
    }

    private fun stripWakeAndPoliteness(input: String, callsign: String): String {
        val escaped = Regex.escape(callsign.trim().ifBlank { "Nova" })
        return input.trim()
            .replace(Regex("^(?:(?:hey|ok|okay|hi|hello)\\s+(?:$escaped|nova)|$escaped|nova)[,\\s:]+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^(?:please|can you|could you|kindly|ab|zara|jara)\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
            .trimEnd('.', '?', '!')
    }
}
