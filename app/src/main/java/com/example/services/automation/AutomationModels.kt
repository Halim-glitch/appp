package com.example.services.automation

import com.example.services.device.ToolExecutionStatus

/**
 * Reusable generic Android UI automation capabilities supported across applications.
 */
enum class AutomationActionType(val wireId: String) {
    OPEN_APP("open_app"),
    NAVIGATE_SCREEN("navigate_screen"),
    SEARCH_TEXT("search_text"),
    INPUT_TEXT("input_text"),
    TAP_ELEMENT("tap_element"),
    LONG_PRESS_ELEMENT("long_press_element"),
    SCROLL_VERTICAL("scroll_vertical"),
    SCROLL_HORIZONTAL("scroll_horizontal"),
    SWIPE("swipe"),
    GO_BACK("go_back"),
    OPEN_MENU("open_menu"),
    SELECT_ITEM("select_item"),
    TOGGLE_SETTING("toggle_setting"),
    MEDIA_PLAY_PAUSE("media_play_pause"),
    SEEK_MEDIA("seek_media"),
    ENTER_FULLSCREEN("enter_fullscreen"),
    LIKE_CONTENT("like_content"),
    UNLIKE_CONTENT("unlike_content"),
    FOLLOW_ACCOUNT("follow_account"),
    UNFOLLOW_ACCOUNT("unfollow_account"),
    SUBSCRIBE_CHANNEL("subscribe_channel"),
    UNSUBSCRIBE_CHANNEL("unsubscribe_channel"),
    SELECT_TAB("select_tab"),
    READ_VISIBLE_TEXT("read_visible_text"),
    DETECT_DIALOG("detect_dialog"),
    DISMISS_SAFE_DIALOG("dismiss_safe_dialog"),
    VERIFY_ACTION("verify_action"),
    RECOVER_SCREEN("recover_screen"),
    SAFE_DELETE_TARGET("safe_delete_target"),
    OPEN_UNINSTALL_FLOW("open_uninstall_flow")
}

/**
 * Execution channel selected for a given automation step.
 * Accessibility node actions are always preferred; coordinate gestures and OCR/visual
 * analysis are used strictly as dynamic fallbacks when node metadata is unavailable.
 */
enum class AutomationExecutionMethod {
    ACCESSIBILITY_NODE,
    ACCESSIBILITY_GESTURE,
    INTENT_LAUNCH,
    OCR_VISUAL_FALLBACK,
    SYSTEM_GLOBAL_ACTION
}

/**
 * Bounded retry & scroll-to-find policy for an automation step.
 * Retries are permitted only for safe/idempotent lookups and never loop infinitely.
 */
data class AutomationRetryPolicy(
    val maxRetries: Int = 2,
    val retryDelayMs: Long = 650L,
    val scrollOnNotFound: Boolean = false,
    val maxScrollAttempts: Int = 2,
    val allowRetryOnlyIfIdempotent: Boolean = true
) {
    companion object {
        val NO_RETRY = AutomationRetryPolicy(maxRetries = 0, scrollOnNotFound = false, maxScrollAttempts = 0)
        val SAFE_LOOKUP = AutomationRetryPolicy(maxRetries = 2, retryDelayMs = 600L, scrollOnNotFound = true, maxScrollAttempts = 2)
        val STATE_TRANSITION = AutomationRetryPolicy(maxRetries = 1, retryDelayMs = 700L, scrollOnNotFound = false, maxScrollAttempts = 0)
    }
}

/**
 * Post-action verification condition checked against the freshly observed screen state.
 */
sealed interface VerificationCondition {
    data object None : VerificationCondition
    data class ForegroundPackageMatches(val packageKeywords: List<String>) : VerificationCondition
    data class VisibleTextContainsAny(val keywords: List<String>) : VerificationCondition
    data class ToggleStateEquals(val targetHint: String, val expectedActive: Boolean) : VerificationCondition
    data object ScreenFingerprintChanged : VerificationCondition
    data object NotLoading : VerificationCondition
    data class AllOf(val conditions: List<VerificationCondition>) : VerificationCondition
}

/**
 * Structured internal representation of a single UI automation action step.
 */
data class AutomationActionSpec(
    val actionType: AutomationActionType,
    val targetDescription: String,
    val targetAppName: String = "",
    val targetAppPackage: String = "",
    val queryOrText: String = "",
    val secondaryValue: String = "",
    val numericValue: Int? = null,
    val occurrenceIndex: Int? = null,
    val expectedScreenState: String = "",
    val executionMethod: AutomationExecutionMethod = AutomationExecutionMethod.ACCESSIBILITY_NODE,
    val timeoutMs: Long = 10_000L,
    val retryPolicy: AutomationRetryPolicy = AutomationRetryPolicy.STATE_TRANSITION,
    val verificationCondition: VerificationCondition = VerificationCondition.None,
    val isReversible: Boolean = true,
    val requiresExplicitConfirmation: Boolean = false,
    val idempotencyKey: String? = null
)

/**
 * Verification & execution outcome for a single step or complete workflow.
 */
data class AutomationActionResult(
    val actionType: AutomationActionType,
    val status: String,
    val success: Boolean,
    val verified: Boolean = false,
    val message: String,
    val executedMethod: AutomationExecutionMethod = AutomationExecutionMethod.ACCESSIBILITY_NODE,
    val screenChanged: Boolean = false,
    val matchedLabel: String? = null,
    val clarificationPrompt: String? = null,
    val clarificationOptions: List<String> = emptyList(),
    val requiresConfirmation: Boolean = false,
    val confirmationPrompt: String? = null,
    val missingPermission: String? = null,
    val metadata: Map<String, String> = emptyMap()
) {
    val isPermissionBlocked: Boolean
        get() = status == ToolExecutionStatus.PERMISSION_REQUIRED
}

/**
 * High-level screen state classification produced by [ScreenUnderstandingEngine].
 */
enum class ObservedScreenKind {
    UNKNOWN,
    LOADING,
    HOME_FEED,
    SEARCH_ENTRY,
    SEARCH_RESULTS,
    PROFILE_PAGE,
    VIDEO_PLAYER,
    REELS_OR_SHORTS,
    DIALOG_OVERLAY,
    SETTINGS_SCREEN,
    PROTECTED_SENSITIVE
}

/**
 * Detected toggle state for controls like Follow/Following, Like/Liked, Subscribe/Subscribed.
 */
enum class BinaryUiState {
    ACTIVE,
    INACTIVE,
    PENDING,
    UNKNOWN
}

data class DetectedDialogInfo(
    val title: String,
    val buttons: List<String>,
    val isSystemPermissionOrSecurity: Boolean,
    val isDestructiveConfirmation: Boolean,
    val safeDismissLabel: String?
)

data class ScreenStateAnalysis(
    val foregroundPackage: String,
    val screenKind: ObservedScreenKind,
    val isLoading: Boolean,
    val isSensitiveProtected: Boolean,
    val uiFingerprint: String,
    val detectedDialog: DetectedDialogInfo? = null,
    val visibleTexts: List<String> = emptyList(),
    val clickableItems: List<String> = emptyList(),
    val editableFields: List<String> = emptyList(),
    val ocrFallbackUsed: Boolean = false
)

/**
 * High-level structured automation plan emitted by [NaturalLanguageAutomationPlanner].
 * Plans are executed via an observe -> plan -> act -> verify -> continue loop rather than blindly.
 */
sealed interface AutomationPlan {
    val rawCommand: String
    val progressHintEn: String
    val progressHintHi: String
    val progressHintHinglish: String
    val isMultiStep: Boolean

    data class InstagramWorkflow(
        override val rawCommand: String,
        val openAppFirst: Boolean = false,
        val searchQuery: String? = null,
        val openFollowers: Boolean = false,
        val openOwnProfile: Boolean = false,
        val followAction: FollowDirective = FollowDirective.NONE,
        val likeCurrentContent: Boolean = false,
        val playReel: Boolean = false,
        val nextReel: Boolean = false,
        val preferredUsernameHint: String? = null,
        override val progressHintEn: String = "Opening Instagram…",
        override val progressHintHi: String = "इंस्टाग्राम पर काम कर रहा हूँ…",
        override val progressHintHinglish: String = "Instagram par action kar raha hoon…"
    ) : AutomationPlan {
        override val isMultiStep: Boolean
            get() = listOf(
                openAppFirst,
                !searchQuery.isNullOrBlank(),
                followAction != FollowDirective.NONE,
                likeCurrentContent,
                openFollowers,
                playReel,
                nextReel
            ).count { it } > 1 || !searchQuery.isNullOrBlank()
    }

    data class YouTubeWorkflow(
        override val rawCommand: String,
        val openAppFirst: Boolean = false,
        val searchQuery: String? = null,
        val autoPlay: Boolean = false,
        val resultIndex: Int = 1,
        val playbackControl: MediaDirective = MediaDirective.NONE,
        val likeVideo: Boolean = false,
        val subscribeChannel: Boolean = false,
        val enterFullscreen: Boolean = false,
        val seekToSeconds: Int? = null,
        val nextVideo: Boolean = false,
        override val progressHintEn: String = "Opening YouTube…",
        override val progressHintHi: String = "यूट्यूब पर काम कर रहा हूँ…",
        override val progressHintHinglish: String = "YouTube par action kar raha hoon…"
    ) : AutomationPlan {
        override val isMultiStep: Boolean
            get() = !searchQuery.isNullOrBlank() || listOf(
                openAppFirst,
                autoPlay,
                likeVideo,
                subscribeChannel,
                enterFullscreen,
                seekToSeconds != null
            ).count { it } > 1
    }

    data class GenericSteps(
        override val rawCommand: String,
        val steps: List<AutomationActionSpec>,
        override val progressHintEn: String = "Working on it…",
        override val progressHintHi: String = "अभी कर रहा हूँ…",
        override val progressHintHinglish: String = "Abhi kar raha hoon…"
    ) : AutomationPlan {
        override val isMultiStep: Boolean get() = steps.size > 1
    }

    data class DestructiveWorkflow(
        override val rawCommand: String,
        val targetKind: DestructiveTargetKind,
        val targetName: String,
        val isIrreversibleHighImpact: Boolean,
        val explicitUserConfirmed: Boolean = false,
        override val progressHintEn: String = "Checking target before proceeding…",
        override val progressHintHi: String = "पहले लक्ष्य की जांच कर रहा हूँ…",
        override val progressHintHinglish: String = "Target verify kar raha hoon…"
    ) : AutomationPlan {
        override val isMultiStep: Boolean get() = true
    }
}

enum class FollowDirective { NONE, FOLLOW, UNFOLLOW }
enum class MediaDirective { NONE, PLAY, PAUSE, RESUME }
enum class DestructiveTargetKind { FILE, PHOTO, MESSAGE, APP_UNINSTALL, ACCOUNT_OR_BULK_DATA }
