package com.example.services.automation

import com.example.services.device.ScreenUiTreeSnapshot
import java.util.Locale

/**
 * Snapshot of the assistant's short-lived UI action context used to resolve follow-up
 * references like "isko follow karo", "ab isko like karo", "usko follow karo", or "agla video kholo".
 */
data class ActionContextState(
    val activePackage: String = "",
    val activeAppName: String = "",
    val screenKind: ObservedScreenKind = ObservedScreenKind.UNKNOWN,
    val selectedProfileName: String? = null,
    val selectedProfileHandle: String? = null,
    val activeVideoTitle: String? = null,
    val activeChannelName: String? = null,
    val lastSearchQuery: String? = null,
    val lastTargetLabel: String? = null,
    val lastActionType: AutomationActionType? = null,
    val updatedAtMs: Long = 0L
) {
    fun isFresh(nowMs: Long, ttlMs: Long = ActionContextTracker.DEFAULT_TTL_MS): Boolean {
        return updatedAtMs > 0L && (nowMs - updatedAtMs) in 0L..ttlMs
    }

    fun toPromptSummary(): String {
        val parts = mutableListOf<String>()
        if (activeAppName.isNotBlank()) parts += "App=$activeAppName ($activePackage)"
        else if (activePackage.isNotBlank()) parts += "Package=$activePackage"
        if (screenKind != ObservedScreenKind.UNKNOWN) parts += "Screen=${screenKind.name.lowercase(Locale.US)}"
        selectedProfileName?.takeIf { it.isNotBlank() }?.let { parts += "Profile=$it" }
        selectedProfileHandle?.takeIf { it.isNotBlank() }?.let { parts += "Handle=@$it" }
        activeVideoTitle?.takeIf { it.isNotBlank() }?.let { parts += "Video=$it" }
        activeChannelName?.takeIf { it.isNotBlank() }?.let { parts += "Channel=$it" }
        lastSearchQuery?.takeIf { it.isNotBlank() }?.let { parts += "LastSearch=$it" }
        return parts.joinToString(" | ")
    }
}

/**
 * Resolved contextual reference for pronoun/demonstrative follow-up commands.
 */
data class ResolvedContextReference(
    val appPackage: String,
    val appName: String,
    val entityLabel: String?,
    val entityKind: String,
    val fromLiveScreen: Boolean
)

/**
 * Thread-safe, short-lived action context tracker that stays synchronized with the live
 * observed screen and automatically invalidates stale targets when the user switches apps
 * or navigates to a different profile/video.
 */
class ActionContextTracker(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var state: ActionContextState = ActionContextState()

    @Synchronized
    fun current(): ActionContextState {
        val now = clockMs()
        if (!state.isFresh(now, ttlMs)) {
            state = ActionContextState()
        }
        return state
    }

    @Synchronized
    fun clear() {
        state = ActionContextState()
    }

    @Synchronized
    fun recordAppContext(
        packageName: String,
        appName: String = inferAppName(packageName),
        screenKind: ObservedScreenKind = ObservedScreenKind.UNKNOWN,
        actionType: AutomationActionType? = null
    ) {
        val now = clockMs()
        val pkg = packageName.trim()
        val switchedApp = pkg.isNotBlank() &&
            state.activePackage.isNotBlank() &&
            !state.activePackage.equals(pkg, ignoreCase = true)

        state = if (switchedApp) {
            // App changed: discard stale profile/video references from previous app
            ActionContextState(
                activePackage = pkg,
                activeAppName = appName.ifBlank { inferAppName(pkg) },
                screenKind = screenKind,
                lastActionType = actionType,
                updatedAtMs = now
            )
        } else {
            state.copy(
                activePackage = pkg.ifBlank { state.activePackage },
                activeAppName = appName.ifBlank { state.activeAppName.ifBlank { inferAppName(pkg) } },
                screenKind = if (screenKind != ObservedScreenKind.UNKNOWN) screenKind else state.screenKind,
                lastActionType = actionType ?: state.lastActionType,
                updatedAtMs = now
            )
        }
    }

    @Synchronized
    fun recordProfileContext(
        packageName: String,
        profileName: String?,
        profileHandle: String? = null,
        actionType: AutomationActionType? = null
    ) {
        val now = clockMs()
        val pkg = packageName.trim().ifBlank { state.activePackage }
        state = state.copy(
            activePackage = pkg,
            activeAppName = inferAppName(pkg).ifBlank { state.activeAppName },
            screenKind = ObservedScreenKind.PROFILE_PAGE,
            selectedProfileName = profileName?.trim()?.takeIf { it.isNotBlank() } ?: state.selectedProfileName,
            selectedProfileHandle = profileHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: state.selectedProfileHandle,
            activeVideoTitle = null,
            activeChannelName = null,
            lastTargetLabel = profileName?.trim()?.takeIf { it.isNotBlank() } ?: profileHandle ?: state.lastTargetLabel,
            lastActionType = actionType ?: state.lastActionType,
            updatedAtMs = now
        )
    }

    @Synchronized
    fun recordVideoContext(
        packageName: String,
        videoTitle: String?,
        channelName: String? = null,
        actionType: AutomationActionType? = null
    ) {
        val now = clockMs()
        val pkg = packageName.trim().ifBlank { state.activePackage }
        state = state.copy(
            activePackage = pkg,
            activeAppName = inferAppName(pkg).ifBlank { state.activeAppName },
            screenKind = ObservedScreenKind.VIDEO_PLAYER,
            activeVideoTitle = videoTitle?.trim()?.takeIf { it.isNotBlank() } ?: state.activeVideoTitle,
            activeChannelName = channelName?.trim()?.takeIf { it.isNotBlank() } ?: state.activeChannelName,
            selectedProfileName = null,
            selectedProfileHandle = null,
            lastTargetLabel = videoTitle?.trim()?.takeIf { it.isNotBlank() } ?: state.lastTargetLabel,
            lastActionType = actionType ?: state.lastActionType,
            updatedAtMs = now
        )
    }

    @Synchronized
    fun recordSearchContext(
        packageName: String,
        query: String,
        actionType: AutomationActionType = AutomationActionType.SEARCH_TEXT
    ) {
        val now = clockMs()
        val pkg = packageName.trim().ifBlank { state.activePackage }
        state = state.copy(
            activePackage = pkg,
            activeAppName = inferAppName(pkg).ifBlank { state.activeAppName },
            screenKind = ObservedScreenKind.SEARCH_RESULTS,
            lastSearchQuery = query.trim().takeIf { it.isNotBlank() },
            lastTargetLabel = query.trim().takeIf { it.isNotBlank() },
            lastActionType = actionType,
            updatedAtMs = now
        )
    }

    /**
     * Reconciles stored context with a freshly observed [ScreenUiTreeSnapshot].
     * Never keeps outdated profile/video metadata when the live screen shows a different app
     * or a different visible target.
     */
    @Synchronized
    fun syncWithObservedScreen(snapshot: ScreenUiTreeSnapshot?, analysis: ScreenStateAnalysis? = null) {
        if (snapshot == null) return
        val fgPkg = snapshot.foregroundPackage.trim()
        if (fgPkg.isBlank()) return
        // Ignore NOVA's own overlay/activity so context survives briefly returning to NOVA
        if (fgPkg.contains("novaai", ignoreCase = true) || fgPkg == "com.example") return

        val now = clockMs()
        val switchedApp = state.activePackage.isNotBlank() &&
            !state.activePackage.equals(fgPkg, ignoreCase = true)

        val resolvedKind = analysis?.screenKind ?: state.screenKind
        val base = if (switchedApp) {
            ActionContextState(
                activePackage = fgPkg,
                activeAppName = inferAppName(fgPkg),
                screenKind = resolvedKind,
                updatedAtMs = now
            )
        } else {
            state.copy(
                activePackage = fgPkg,
                activeAppName = inferAppName(fgPkg).ifBlank { state.activeAppName },
                screenKind = if (resolvedKind != ObservedScreenKind.UNKNOWN) resolvedKind else state.screenKind,
                updatedAtMs = now
            )
        }

        // Invalidate stored profile name if live Instagram profile screen no longer shows it
        val visibleJoined = snapshot.visibleTexts.joinToString(" ").lowercase(Locale.US)
        val reconciledProfile = base.selectedProfileName?.takeIf { prev ->
            resolvedKind != ObservedScreenKind.PROFILE_PAGE ||
                visibleJoined.isBlank() ||
                prev.lowercase(Locale.US).split(" ").any { token -> token.length >= 3 && visibleJoined.contains(token) }
        }
        val reconciledVideo = base.activeVideoTitle?.takeIf { prev ->
            resolvedKind != ObservedScreenKind.VIDEO_PLAYER ||
                visibleJoined.isBlank() ||
                prev.lowercase(Locale.US).split(" ").any { token -> token.length >= 3 && visibleJoined.contains(token) }
        }

        state = base.copy(
            selectedProfileName = reconciledProfile,
            selectedProfileHandle = if (reconciledProfile == null && resolvedKind == ObservedScreenKind.PROFILE_PAGE) {
                null
            } else {
                base.selectedProfileHandle
            },
            activeVideoTitle = reconciledVideo
        )
    }

    /**
     * Resolves anaphoric commands ("isko", "usko", "ye profile", "is video", "agla video")
     * using live screen observation first and fresh action context second.
     */
    @Synchronized
    fun resolveReference(
        rawCommand: String,
        liveSnapshot: ScreenUiTreeSnapshot? = null
    ): ResolvedContextReference {
        if (liveSnapshot != null) {
            val analysis = ScreenUnderstandingEngine.analyze(liveSnapshot)
            syncWithObservedScreen(liveSnapshot, analysis)
        }
        val ctx = current()
        val livePkg = liveSnapshot?.foregroundPackage?.trim().orEmpty()
            .takeUnless { it.contains("novaai", ignoreCase = true) || it == "com.example" }
            .orEmpty()
        val pkg = livePkg.ifBlank { ctx.activePackage }
        val appName = inferAppName(pkg).ifBlank { ctx.activeAppName }

        val lower = rawCommand.lowercase(Locale.US)
        val prefersVideo = lower.contains("video") || lower.contains("channel") ||
            lower.contains("episode") || lower.contains("reel") ||
            pkg.contains("youtube", ignoreCase = true)
        val prefersProfile = lower.contains("profile") || lower.contains("account") ||
            lower.contains("follow") || lower.contains("unfollow") ||
            pkg.contains("instagram", ignoreCase = true)

        return when {
            prefersProfile -> ResolvedContextReference(
                appPackage = pkg,
                appName = appName.ifBlank { "Instagram" },
                entityLabel = ctx.selectedProfileName ?: ctx.selectedProfileHandle ?: ctx.lastSearchQuery,
                entityKind = "profile",
                fromLiveScreen = livePkg.isNotBlank()
            )
            prefersVideo -> ResolvedContextReference(
                appPackage = pkg,
                appName = appName.ifBlank { "YouTube" },
                entityLabel = ctx.activeVideoTitle ?: ctx.activeChannelName ?: ctx.lastSearchQuery,
                entityKind = "video",
                fromLiveScreen = livePkg.isNotBlank()
            )
            else -> ResolvedContextReference(
                appPackage = pkg,
                appName = appName,
                entityLabel = ctx.lastTargetLabel ?: ctx.lastSearchQuery,
                entityKind = "screen_item",
                fromLiveScreen = livePkg.isNotBlank()
            )
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 5 * 60_000L

        /** Process-wide shared short-lived context across voice foreground/background & tool calls. */
        val GLOBAL: ActionContextTracker = ActionContextTracker()

        fun inferAppName(packageName: String): String {
            val lower = packageName.trim().lowercase(Locale.US)
            return when {
                lower.contains("instagram") -> "Instagram"
                lower.contains("youtube") -> "YouTube"
                lower.contains("whatsapp") -> "WhatsApp"
                lower.contains("settings") -> "Settings"
                lower.contains("chrome") || lower.contains("browser") -> "Browser"
                lower.contains("gallery") || lower.contains("photos") -> "Photos"
                lower.contains("files") || lower.contains("documentsui") -> "Files"
                lower.contains("messaging") || lower.contains("mms") -> "Messages"
                lower.contains("dialer") || lower.contains("phone") -> "Phone"
                else -> ""
            }
        }
    }
}
