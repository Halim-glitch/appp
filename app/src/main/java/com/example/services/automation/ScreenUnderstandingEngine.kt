package com.example.services.automation

import com.example.services.device.ScreenPrivacyGuard
import com.example.services.device.ScreenUiElementSummary
import com.example.services.device.ScreenUiTreeSnapshot
import com.example.services.device.SensitiveActionClassifier
import java.security.MessageDigest
import java.util.Locale

data class ProfileCandidateMatch(
    val displayLabel: String,
    val usernameHint: String,
    val subtitle: String,
    val score: Int,
    val occurrenceIndex: Int
)

sealed interface ProfileSelectionOutcome {
    data class Selected(val candidate: ProfileCandidateMatch) : ProfileSelectionOutcome
    data class Ambiguous(val candidates: List<ProfileCandidateMatch>, val prompt: String) : ProfileSelectionOutcome
    data class NotFound(val reason: String) : ProfileSelectionOutcome
}

data class VideoCandidateMatch(
    val titleLabel: String,
    val score: Int,
    val resultPosition: Int
)

/**
 * Optional visual / OCR fallback provider invoked ONLY when Accessibility node metadata
 * is missing or incomplete and the screen fingerprint has changed.
 */
fun interface VisualOcrFallbackAnalyzer {
    suspend fun analyzeVisibleTarget(
        targetDescription: String,
        screenFingerprint: String
    ): VisualTargetMatch?
}

data class VisualTargetMatch(
    val label: String,
    val normalizedCenterX: Float,
    val normalizedCenterY: Float,
    val confidence: Float
)

/**
 * Pure-Kotlin screen state analyzer powering the Observe & Verify stages of the
 * automation loop:
 * - Classifies active app screen kind (loading, feed, search, results, profile, video player, dialog).
 * - Computes deterministic UI fingerprints to detect screen transitions and skip redundant OCR/captures.
 * - Inspects toggle states (Follow/Following, Like/Liked, Subscribe/Subscribed) reliably.
 * - Scores Instagram profile candidates and YouTube video results with ambiguity protection.
 * - Classifies dialogs into safe-dismissible vs system-permission/destructive dialogs.
 */
object ScreenUnderstandingEngine {

    private val SAFE_DISMISS_LABELS = listOf(
        "not now", "maybe later", "no thanks", "skip", "dismiss", "cancel", "close", "got it"
    )

    private val DESTRUCTIVE_DIALOG_MARKERS = listOf(
        "delete", "uninstall", "remove permanently", "erase", "wipe", "factory reset", "deactivate"
    )

    private val LOADING_TEXT_MARKERS = listOf(
        "loading", "please wait", "searching…", "searching...", "connecting"
    )

    fun computeFingerprint(snapshot: ScreenUiTreeSnapshot?): String {
        if (snapshot == null) return "empty"
        val canonical = buildString {
            append(snapshot.foregroundPackage.trim().lowercase(Locale.US))
            append("|")
            append(snapshot.visibleTexts.take(30).joinToString(";"))
            append("|")
            append(snapshot.clickableItems.take(25).joinToString(";"))
            append("|")
            append(
                snapshot.elements.take(30).joinToString(";") { el ->
                    "${el.viewId}:${el.isSelected}:${el.isChecked}:${el.text.take(24)}:${el.contentDescription.take(24)}"
                }
            )
        }
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            digest.take(12).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            canonical.hashCode().toString()
        }
    }

    fun analyze(snapshot: ScreenUiTreeSnapshot?): ScreenStateAnalysis {
        if (snapshot == null) {
            return ScreenStateAnalysis(
                foregroundPackage = "",
                screenKind = ObservedScreenKind.UNKNOWN,
                isLoading = true,
                isSensitiveProtected = false,
                uiFingerprint = "empty"
            )
        }
        val pkg = snapshot.foregroundPackage.trim()
        val fingerprint = computeFingerprint(snapshot)

        if (snapshot.isSensitiveScreen || ScreenPrivacyGuard.isSensitivePackage(pkg)) {
            return ScreenStateAnalysis(
                foregroundPackage = pkg,
                screenKind = ObservedScreenKind.PROTECTED_SENSITIVE,
                isLoading = false,
                isSensitiveProtected = true,
                uiFingerprint = fingerprint,
                visibleTexts = snapshot.visibleTexts,
                clickableItems = snapshot.clickableItems,
                editableFields = snapshot.editableFields
            )
        }

        val isLoading = detectLoadingState(snapshot)
        val dialog = detectDialog(snapshot)
        val screenKind = classifyScreenKind(snapshot, isLoading, dialog)

        return ScreenStateAnalysis(
            foregroundPackage = pkg,
            screenKind = screenKind,
            isLoading = isLoading,
            isSensitiveProtected = false,
            uiFingerprint = fingerprint,
            detectedDialog = dialog,
            visibleTexts = snapshot.visibleTexts,
            clickableItems = snapshot.clickableItems,
            editableFields = snapshot.editableFields
        )
    }

    fun detectLoadingState(snapshot: ScreenUiTreeSnapshot): Boolean {
        val hasProgressBar = snapshot.elements.any {
            it.className.contains("ProgressBar", ignoreCase = true) ||
                it.viewId.contains("loading", ignoreCase = true) ||
                it.viewId.contains("shimmer", ignoreCase = true) ||
                it.viewId.contains("spinner", ignoreCase = true)
        }
        if (hasProgressBar && snapshot.clickableItems.size <= 4) return true
        if (snapshot.visibleTexts.isEmpty() && snapshot.clickableItems.isEmpty()) return true
        val allText = snapshot.visibleTexts.joinToString(" ").lowercase(Locale.US)
        if (snapshot.visibleTexts.size <= 3 && LOADING_TEXT_MARKERS.any { allText.contains(it) }) {
            return true
        }
        return false
    }

    fun detectDialog(snapshot: ScreenUiTreeSnapshot): DetectedDialogInfo? {
        val pkgLower = snapshot.foregroundPackage.lowercase(Locale.US)
        val isPermissionPkg = pkgLower.contains("permissioncontroller") ||
            pkgLower.contains("packageinstaller")

        val hasDialogNode = snapshot.elements.any {
            it.className.contains("Dialog", ignoreCase = true) ||
                it.viewId.contains("alertTitle", ignoreCase = true) ||
                it.viewId.contains("buttonPanel", ignoreCase = true) ||
                it.viewId.contains("bottom_sheet", ignoreCase = true)
        }

        val buttons = snapshot.clickableItems
        val hasSystemPermButton = buttons.any { SensitiveActionClassifier.isHardBlockedSystemPermissionButton(it) }
        val safeDismiss = buttons.firstOrNull { label ->
            val lower = label.trim().lowercase(Locale.US)
            SAFE_DISMISS_LABELS.any { lower == it }
        }
        val combinedText = (snapshot.visibleTexts + buttons).joinToString(" ").lowercase(Locale.US)
        val isDestructive = DESTRUCTIVE_DIALOG_MARKERS.any { combinedText.contains(it) }

        if (!hasDialogNode && !isPermissionPkg && !hasSystemPermButton && safeDismiss == null) {
            return null
        }

        // Only treat safeDismiss as a dialog if the screen actually looks like an overlay or modal
        if (!hasDialogNode && !isPermissionPkg && !hasSystemPermButton && snapshot.visibleTexts.size > 14) {
            return null
        }

        return DetectedDialogInfo(
            title = snapshot.visibleTexts.firstOrNull().orEmpty(),
            buttons = buttons.take(8),
            isSystemPermissionOrSecurity = isPermissionPkg || hasSystemPermButton,
            isDestructiveConfirmation = isDestructive,
            safeDismissLabel = if (isPermissionPkg || hasSystemPermButton) null else safeDismiss
        )
    }

    private fun classifyScreenKind(
        snapshot: ScreenUiTreeSnapshot,
        isLoading: Boolean,
        dialog: DetectedDialogInfo?
    ): ObservedScreenKind {
        if (isLoading) return ObservedScreenKind.LOADING
        if (dialog != null) return ObservedScreenKind.DIALOG_OVERLAY

        val pkg = snapshot.foregroundPackage.lowercase(Locale.US)
        val allLower = (snapshot.visibleTexts + snapshot.clickableItems).joinToString(" ").lowercase(Locale.US)

        if (pkg.contains("settings")) return ObservedScreenKind.SETTINGS_SCREEN

        if (pkg.contains("youtube")) {
            val hasPlayerControls = listOf(
                "pause video", "play video", "enter full screen", "exit full screen",
                "next video", "previous video", "like this video", "dislike this video"
            ).any { allLower.contains(it) } ||
                snapshot.elements.any { it.viewId.contains("player", ignoreCase = true) && it.viewId.contains("watch", ignoreCase = true) }
            if (hasPlayerControls) return ObservedScreenKind.VIDEO_PLAYER

            val hasShorts = allLower.contains("shorts") && (allLower.contains("remix") || allLower.contains("comments"))
            if (hasShorts) return ObservedScreenKind.REELS_OR_SHORTS

            if (snapshot.editableFields.isNotEmpty() && snapshot.visibleTexts.size <= 12) {
                return ObservedScreenKind.SEARCH_ENTRY
            }
            if (allLower.contains("search youtube") && snapshot.visibleTexts.size > 6) {
                return ObservedScreenKind.SEARCH_RESULTS
            }
            return ObservedScreenKind.HOME_FEED
        }

        if (pkg.contains("instagram")) {
            val isProfile = (allLower.contains("followers") && allLower.contains("following")) ||
                (allLower.contains("posts") && (allLower.contains("follow") || allLower.contains("message") || allLower.contains("edit profile")))
            if (isProfile) return ObservedScreenKind.PROFILE_PAGE

            val isReels = allLower.contains("reels") && (allLower.contains("audio") || allLower.contains("original audio") || allLower.contains("comment"))
            if (isReels) return ObservedScreenKind.REELS_OR_SHORTS

            if (snapshot.editableFields.any { it.contains("search", ignoreCase = true) }) {
                return if (snapshot.visibleTexts.size > 6) {
                    ObservedScreenKind.SEARCH_RESULTS
                } else {
                    ObservedScreenKind.SEARCH_ENTRY
                }
            }
            return ObservedScreenKind.HOME_FEED
        }

        if (snapshot.editableFields.any { it.contains("search", ignoreCase = true) }) {
            return ObservedScreenKind.SEARCH_RESULTS
        }
        return ObservedScreenKind.UNKNOWN
    }

    /**
     * Inspects whether Follow is currently Active (Following), Pending (Requested),
     * Inactive (Follow / Follow Back), or Unknown.
     */
    fun inspectFollowState(snapshot: ScreenUiTreeSnapshot): BinaryUiState {
        val labels = (snapshot.clickableItems + snapshot.elements.mapNotNull {
            listOf(it.text, it.contentDescription).firstOrNull { s -> s.isNotBlank() }
        }).map { it.trim().lowercase(Locale.US) }

        if (labels.any { it == "following" || it.startsWith("following ") || it.contains("unfollow") }) {
            return BinaryUiState.ACTIVE
        }
        if (labels.any { it == "requested" || it.startsWith("requested ") }) {
            return BinaryUiState.PENDING
        }
        if (labels.any { it == "follow" || it == "follow back" || it.startsWith("follow ") }) {
            return BinaryUiState.INACTIVE
        }
        return BinaryUiState.UNKNOWN
    }

    /**
     * Inspects whether the currently visible video/post/reel is already Liked so we NEVER
     * accidentally toggle an existing Like off when the user asks to Like.
     */
    fun inspectLikeState(snapshot: ScreenUiTreeSnapshot): BinaryUiState {
        for (el in snapshot.elements) {
            val combined = "${el.text} ${el.contentDescription} ${el.viewId}".lowercase(Locale.US)
            val isLikeControl = combined.contains("like") && !combined.contains("dislike") && !combined.contains("likely")
            if (!isLikeControl) continue

            if (el.isSelected || el.isChecked) return BinaryUiState.ACTIVE
            if (combined.contains("unlike") ||
                combined.contains("liked") ||
                combined.contains("remove like") ||
                combined.contains("you like this")
            ) {
                return BinaryUiState.ACTIVE
            }
            if (combined.contains("like this video") ||
                combined.contains("like along with") ||
                el.text.equals("Like", ignoreCase = true) ||
                el.contentDescription.equals("Like", ignoreCase = true)
            ) {
                return BinaryUiState.INACTIVE
            }
        }
        val flat = (snapshot.clickableItems + snapshot.visibleTexts).map { it.trim().lowercase(Locale.US) }
        if (flat.any { it == "liked" || it == "unlike" || it.startsWith("unlike ") || it.contains("remove like") }) {
            return BinaryUiState.ACTIVE
        }
        if (flat.any { it == "like" || it.startsWith("like this") || it.startsWith("like along") }) {
            return BinaryUiState.INACTIVE
        }
        return BinaryUiState.UNKNOWN
    }

    /**
     * Inspects whether a YouTube channel is already Subscribed so we NEVER accidentally
     * unsubscribe when the user says "Is channel ko subscribe karo".
     */
    fun inspectSubscribeState(snapshot: ScreenUiTreeSnapshot): BinaryUiState {
        for (el in snapshot.elements) {
            val combined = "${el.text} ${el.contentDescription} ${el.viewId}".lowercase(Locale.US)
            if (!combined.contains("subscrib")) continue

            if (el.isSelected || el.isChecked) return BinaryUiState.ACTIVE
            if (combined.contains("subscribed") ||
                combined.contains("unsubscribe") ||
                combined.contains("notification preference")
            ) {
                return BinaryUiState.ACTIVE
            }
            if (el.text.equals("Subscribe", ignoreCase = true) ||
                combined.startsWith("subscribe to ") ||
                el.contentDescription.equals("Subscribe", ignoreCase = true)
            ) {
                return BinaryUiState.INACTIVE
            }
        }
        val flat = (snapshot.clickableItems + snapshot.visibleTexts).map { it.trim().lowercase(Locale.US) }
        if (flat.any { it == "subscribed" || it.startsWith("subscribed ") || it.contains("unsubscribe") }) {
            return BinaryUiState.ACTIVE
        }
        if (flat.any { it == "subscribe" || it.startsWith("subscribe to ") }) {
            return BinaryUiState.INACTIVE
        }
        return BinaryUiState.UNKNOWN
    }

    /**
     * Inspects whether YouTube / media playback is currently active (playing vs paused).
     */
    fun inspectPlaybackState(snapshot: ScreenUiTreeSnapshot): BinaryUiState {
        val all = (snapshot.clickableItems + snapshot.elements.map { "${it.text} ${it.contentDescription}" })
            .map { it.trim().lowercase(Locale.US) }
        if (all.any { it.contains("pause video") || it == "pause" || it.contains("pause player") }) {
            return BinaryUiState.ACTIVE
        }
        if (all.any { it.contains("play video") || it == "play" || it.contains("resume video") }) {
            return BinaryUiState.INACTIVE
        }
        return BinaryUiState.UNKNOWN
    }

    /**
     * Evaluates a [VerificationCondition] against a freshly observed [ScreenUiTreeSnapshot].
     */
    fun verifyCondition(
        condition: VerificationCondition,
        snapshot: ScreenUiTreeSnapshot?,
        previousFingerprint: String? = null
    ): Boolean {
        val analysis = analyze(snapshot)
        return when (condition) {
            is VerificationCondition.None -> true
            is VerificationCondition.NotLoading -> snapshot != null && !analysis.isLoading
            is VerificationCondition.ScreenFingerprintChanged -> {
                snapshot != null && previousFingerprint != null && analysis.uiFingerprint != previousFingerprint
            }
            is VerificationCondition.ForegroundPackageMatches -> {
                val fg = analysis.foregroundPackage.lowercase(Locale.US)
                fg.isNotBlank() && condition.packageKeywords.any { kw -> fg.contains(kw.lowercase(Locale.US)) }
            }
            is VerificationCondition.VisibleTextContainsAny -> {
                if (snapshot == null) return false
                val combined = (snapshot.visibleTexts + snapshot.clickableItems)
                    .joinToString(" ")
                    .lowercase(Locale.US)
                condition.keywords.any { kw -> kw.isNotBlank() && combined.contains(kw.lowercase(Locale.US)) }
            }
            is VerificationCondition.ToggleStateEquals -> {
                if (snapshot == null) return false
                val hint = condition.targetHint.lowercase(Locale.US)
                val observed = when {
                    hint.contains("follow") -> inspectFollowState(snapshot)
                    hint.contains("like") -> inspectLikeState(snapshot)
                    hint.contains("subscrib") -> inspectSubscribeState(snapshot)
                    hint.contains("play") || hint.contains("pause") -> inspectPlaybackState(snapshot)
                    else -> BinaryUiState.UNKNOWN
                }
                if (condition.expectedActive) {
                    observed == BinaryUiState.ACTIVE || observed == BinaryUiState.PENDING
                } else {
                    observed == BinaryUiState.INACTIVE
                }
            }
            is VerificationCondition.AllOf -> condition.conditions.all {
                verifyCondition(it, snapshot, previousFingerprint)
            }
        }
    }

    /**
     * Scores visible Instagram search results against the requested target name/username.
     * Refuses to blindly pick the first profile when multiple similarly-scored profiles match.
     */
    fun selectBestInstagramProfile(
        query: String,
        snapshot: ScreenUiTreeSnapshot,
        preferredHandleHint: String? = null
    ): ProfileSelectionOutcome {
        val cleanQuery = query.trim().removePrefix("@").lowercase(Locale.US)
        if (cleanQuery.isBlank()) {
            return ProfileSelectionOutcome.NotFound("Profile name or username is empty.")
        }
        val queryTokens = cleanQuery.split(Regex("[\\s._]+")).filter { it.length >= 2 }
        val handleHint = preferredHandleHint?.trim()?.removePrefix("@")?.lowercase(Locale.US).orEmpty()

        val ignoredUiLabels = setOf(
            "search", "clear", "cancel", "back", "recent", "see all", "for you",
            "accounts", "audio", "tags", "places", "reels", "top", "home", "profile",
            "follow", "following", "message"
        )

        val rawCandidates = snapshot.clickableItems
            .map { it.trim() }
            .filter { label ->
                val lower = label.lowercase(Locale.US)
                label.length >= 2 &&
                    lower !in ignoredUiLabels &&
                    !lower.equals(cleanQuery, ignoreCase = false).let { exactSame ->
                        // Exclude the search box echo if it is also an editable field
                        exactSame && snapshot.editableFields.any { ef -> ef.equals(label, ignoreCase = true) }
                    }
            }

        val scored = mutableListOf<ProfileCandidateMatch>()
        rawCandidates.forEachIndexed { idx, label ->
            val lower = label.lowercase(Locale.US)
            val normalizedCompact = lower.replace(Regex("[\\s._]+"), "")
            val queryCompact = cleanQuery.replace(Regex("[\\s._]+"), "")

            var score = 0
            if (lower == cleanQuery || lower == "@$cleanQuery") score += 100
            else if (normalizedCompact == queryCompact) score += 92
            else if (handleHint.isNotBlank() && lower.contains(handleHint)) score += 95
            else if (lower.contains(cleanQuery)) score += 75
            else {
                val matchedTokens = queryTokens.count { lower.contains(it) }
                if (matchedTokens == queryTokens.size && queryTokens.isNotEmpty()) {
                    score += 68
                } else if (matchedTokens > 0) {
                    score += matchedTokens * 28
                }
            }

            if (score > 0) {
                if (lower.contains("verified") || lower.contains("official")) score += 6
                val handleToken = label.split(Regex("\\s+")).firstOrNull {
                    it.contains("_") || it.contains(".") || it.startsWith("@")
                }.orEmpty().removePrefix("@")

                scored += ProfileCandidateMatch(
                    displayLabel = label,
                    usernameHint = handleToken,
                    subtitle = label,
                    score = score,
                    occurrenceIndex = idx
                )
            }
        }

        if (scored.isEmpty()) {
            return ProfileSelectionOutcome.NotFound("No matching profile found for '$query' in the visible search results.")
        }

        val sorted = scored.sortedByDescending { it.score }
        val top = sorted.first()
        val runnerUp = sorted.getOrNull(1)

        // If two distinct profiles have close scores (neither is a clear exact username winner), ask once
        val isAmbiguous = runnerUp != null &&
            !top.displayLabel.equals(runnerUp.displayLabel, ignoreCase = true) &&
            top.score < 95 &&
            (top.score - runnerUp.score) <= 12

        if (isAmbiguous) {
            val topOptions = sorted.distinctBy { it.displayLabel.lowercase(Locale.US) }.take(3)
            val preview = topOptions.joinToString(", ") { it.displayLabel }
            return ProfileSelectionOutcome.Ambiguous(
                candidates = topOptions,
                prompt = "Multiple profiles match '$query': $preview. Which one should I open?"
            )
        }

        return ProfileSelectionOutcome.Selected(top)
    }

    /**
     * Scores visible YouTube video results by query relevance and supports picking either
     * the most relevant result (resultIndex = 1) or the Nth visible result (e.g., 2nd video).
     */
    fun selectYouTubeVideoResult(
        query: String,
        snapshot: ScreenUiTreeSnapshot,
        resultIndex: Int = 1
    ): VideoCandidateMatch? {
        val cleanQuery = query.trim().lowercase(Locale.US)
        val tokens = cleanQuery.split(Regex("\\s+")).filter { it.length >= 2 }

        val uiNoise = setOf(
            "search", "search youtube", "home", "shorts", "subscriptions", "you", "library",
            "navigate up", "back", "clear", "voice search", "cast", "notifications",
            "filter", "all", "videos", "channels", "playlists", "live", "watched", "recently uploaded",
            "subscribe", "subscribed", "more actions", "action menu"
        )

        val candidates = snapshot.clickableItems
            .map { it.trim() }
            .filter { label ->
                val lower = label.lowercase(Locale.US)
                label.length >= 10 &&
                    lower !in uiNoise &&
                    !lower.equals(cleanQuery, ignoreCase = true) &&
                    !lower.startsWith("search ") &&
                    !lower.startsWith("go to channel")
            }

        if (candidates.isEmpty()) return null

        // If user explicitly requested the Nth visible video ("doosra video kholo" -> resultIndex = 2)
        if (resultIndex > 1) {
            val idx = (resultIndex - 1).coerceIn(0, candidates.lastIndex)
            return VideoCandidateMatch(
                titleLabel = candidates[idx],
                score = 80,
                resultPosition = idx + 1
            )
        }

        // Score relevance by title & metadata overlap with query tokens
        val scored = candidates.mapIndexed { idx, label ->
            val lower = label.lowercase(Locale.US)
            var score = 0
            if (cleanQuery.isNotBlank() && lower.contains(cleanQuery)) score += 90
            val matched = tokens.count { lower.contains(it) }
            score += matched * 22
            if (lower.contains("episode") && cleanQuery.contains("episode")) score += 15
            if (lower.contains("latest") || lower.contains("new") || lower.contains("full")) score += 4
            // Slight preference for top organic results on ties
            score += (5 - idx.coerceAtMost(5))
            VideoCandidateMatch(titleLabel = label, score = score, resultPosition = idx + 1)
        }

        return scored.maxByOrNull { it.score }
    }

    /**
     * Verifies whether the currently open profile screen matches the intended person/username.
     */
    fun profileScreenMatchesTarget(query: String, snapshot: ScreenUiTreeSnapshot): Boolean {
        val clean = query.trim().removePrefix("@").lowercase(Locale.US)
        if (clean.isBlank()) return false
        val tokens = clean.split(Regex("[\\s._]+")).filter { it.length >= 2 }
        val combined = (snapshot.visibleTexts + snapshot.clickableItems)
            .joinToString(" ")
            .lowercase(Locale.US)
        if (combined.contains(clean)) return true
        if (tokens.isNotEmpty() && tokens.all { combined.contains(it) }) return true
        val compact = combined.replace(Regex("[\\s._]+"), "")
        val queryCompact = clean.replace(Regex("[\\s._]+"), "")
        return queryCompact.length >= 3 && compact.contains(queryCompact)
    }

    /**
     * Inspects whether a target element's bounding box string ("left,top,right,bottom") is valid.
     */
    fun parseElementCenter(bounds: String): Pair<Float, Float>? {
        val parts = bounds.split(",").mapNotNull { it.trim().toIntOrNull() }
        if (parts.size != 4) return null
        val (l, t, r, b) = parts
        if (r <= l || b <= t) return null
        return ((l + r) / 2f) to ((t + b) / 2f)
    }
}
