package com.example.services.automation

import com.example.services.device.ActionIdempotencyGuard
import com.example.services.device.ScreenPrivacyGuard
import com.example.services.device.ScreenUiTreeSnapshot
import com.example.services.device.ToolExecutionStatus
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.util.Locale

/**
 * Reusable Android UI Automation Execution Engine built around an
 * **Observe -> Plan -> Act -> Verify -> Continue** loop.
 *
 * Capabilities:
 * - Generic reusable UI actions (open app, search, input, tap, long-press, scroll, swipe, back,
 *   toggle setting, play/pause, seek, fullscreen, like, follow, subscribe, dialog detection/dismissal,
 *   recovery, safe delete/uninstall).
 * - Full state-aware Instagram automation workflow (launch, search, profile scoring & ambiguity
 *   clarification, profile verification, Follow/Already-Following/Unfollow, Like, Reels, Followers).
 * - Full state-aware YouTube automation workflow (launch, search, relevance/Nth result selection,
 *   playback verification, play/pause/resume, already-liked protection, already-subscribed protection,
 *   safe optional notification-popup handling, fullscreen, timestamp seeking, next video).
 * - Global idempotency deduplication, bounded retries, stale-coordinate protection, loading-screen
 *   settling, and synchronized Hindi/Hinglish/English voice feedback.
 */
class GenericAppAutomationEngine(
    private val backend: UiAutomationBackend,
    private val contextTracker: ActionContextTracker = ActionContextTracker.GLOBAL,
    private val idempotencyGuard: ActionIdempotencyGuard = ActionIdempotencyGuard.GLOBAL,
    private val stepDelayMs: Long = 550L,
    private val settlePollDelayMs: Long = 350L
) {

    /**
     * Executes a structured [AutomationPlan] using an iterative observe -> act -> verify loop.
     */
    suspend fun executePlan(
        plan: AutomationPlan,
        languageCode: String? = null,
        onProgress: (String) -> Unit = {}
    ): AutomationActionResult {
        if (plan.isMultiStep) {
            val progress = AutomationVoiceFeedback.progressForPlan(plan, languageCode)
            if (progress.isNotBlank()) onProgress(progress)
        }

        return when (plan) {
            is AutomationPlan.InstagramWorkflow -> executeInstagramWorkflow(plan, languageCode)
            is AutomationPlan.YouTubeWorkflow -> executeYouTubeWorkflow(plan, languageCode)
            is AutomationPlan.GenericSteps -> executeGenericSteps(plan.steps, languageCode)
            is AutomationPlan.DestructiveWorkflow -> executeDestructiveWorkflow(plan, languageCode)
        }
    }

    /**
     * Executes a single generic [AutomationActionSpec] with pre-observation, idempotency check,
     * Accessibility-first execution, OCR/visual fallback, scroll-to-find (when safe), and
     * post-action verification.
     */
    suspend fun executeStep(
        spec: AutomationActionSpec,
        languageCode: String? = null
    ): AutomationActionResult {
        // 1. Pre-observe current screen & guard protected financial/auth screens
        val preSnapshot = backend.captureScreenTree()
        val preAnalysis = ScreenUnderstandingEngine.analyze(preSnapshot)
        if (preAnalysis.isSensitiveProtected && spec.actionType != AutomationActionType.OPEN_APP) {
            return AutomationActionResult(
                actionType = spec.actionType,
                status = ToolExecutionStatus.UNSUPPORTED,
                success = false,
                message = AutomationVoiceFeedback.protectedScreenBlocked(languageCode)
            )
        }
        contextTracker.syncWithObservedScreen(preSnapshot, preAnalysis)

        // 2. Global idempotency guard for side-effecting steps
        val dedupKey = spec.idempotencyKey ?: ActionIdempotencyGuard.keyFor(
            "auto_${spec.actionType.wireId}",
            preAnalysis.foregroundPackage,
            spec.targetDescription,
            spec.queryOrText,
            spec.numericValue?.toString().orEmpty()
        )
        val dedupWindow = when (spec.actionType) {
            AutomationActionType.SCROLL_VERTICAL,
            AutomationActionType.SCROLL_HORIZONTAL,
            AutomationActionType.SWIPE,
            AutomationActionType.GO_BACK -> ActionIdempotencyGuard.NAVIGATION_STEP_WINDOW_MS
            AutomationActionType.SAFE_DELETE_TARGET,
            AutomationActionType.OPEN_UNINSTALL_FLOW -> ActionIdempotencyGuard.SENSITIVE_WINDOW_MS
            else -> ActionIdempotencyGuard.UI_ACTION_WINDOW_MS
        }
        val isReadOnly = spec.actionType in setOf(
            AutomationActionType.READ_VISIBLE_TEXT,
            AutomationActionType.DETECT_DIALOG,
            AutomationActionType.VERIFY_ACTION
        )
        if (!isReadOnly && idempotencyGuard.isDuplicate(dedupKey, dedupWindow)) {
            return AutomationActionResult(
                actionType = spec.actionType,
                status = ToolExecutionStatus.CANCELLED,
                success = false,
                message = "Prevented duplicate '${spec.targetDescription}' action during retry."
            )
        }

        // 3. Execute action by capability
        val result = when (spec.actionType) {
            AutomationActionType.OPEN_APP -> {
                val ok = backend.launchApp(
                    appName = spec.targetAppName.ifBlank { spec.targetDescription },
                    packageHint = spec.targetAppPackage
                )
                if (ok) {
                    val settled = waitForScreenToSettle(
                        expectedPackageKeywords = spec.targetAppPackage.takeIf { it.isNotBlank() }?.let { listOf(it) }
                            ?: emptyList(),
                        maxPolls = 4
                    )
                    contextTracker.recordAppContext(
                        packageName = settled?.foregroundPackage.orEmpty().ifBlank { spec.targetAppPackage },
                        appName = spec.targetAppName.ifBlank { spec.targetDescription },
                        actionType = AutomationActionType.OPEN_APP
                    )
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = ScreenUnderstandingEngine.verifyCondition(spec.verificationCondition, settled, preAnalysis.uiFingerprint),
                        message = AutomationVoiceFeedback.openingApp(
                            spec.targetAppName.ifBlank { spec.targetDescription },
                            languageCode
                        ),
                        executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                        screenChanged = true
                    )
                } else {
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.NOT_FOUND,
                        success = false,
                        message = "Could not open ${spec.targetAppName.ifBlank { spec.targetDescription }}."
                    )
                }
            }

            AutomationActionType.TOGGLE_SETTING -> {
                val target = spec.queryOrText.ifBlank { "main" }
                val ok = backend.openSettingsTarget(target)
                if (ok) {
                    val settled = waitForScreenToSettle(listOf("settings"), maxPolls = 3)
                    contextTracker.recordAppContext("com.android.settings", "Settings", ObservedScreenKind.SETTINGS_SCREEN, spec.actionType)
                    // If Accessibility is active and a clear switch matching target exists on Settings screen, report honestly
                    val desired = spec.secondaryValue.ifBlank { "toggle" }
                    val msg = AutomationVoiceFeedback.pick(
                        languageCode = languageCode,
                        english = "Opened ${target.replace('_', ' ')} settings so you can turn it $desired safely.",
                        hindi = "${target.replace('_', ' ')} सेटिंग्स खोल दी हैं ताकि आप इसे सुरक्षित रूप से $desired कर सकें।",
                        hinglish = "${target.replace('_', ' ')} settings khol di hain, yahan se safely $desired kar sakte hain."
                    )
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = settled?.foregroundPackage?.contains("settings", ignoreCase = true) == true,
                        message = msg,
                        executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                        screenChanged = true
                    )
                } else {
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.FAILED,
                        success = false,
                        message = "Could not open ${target.replace('_', ' ')} settings."
                    )
                }
            }

            AutomationActionType.TAP_ELEMENT,
            AutomationActionType.SELECT_ITEM,
            AutomationActionType.SELECT_TAB,
            AutomationActionType.OPEN_MENU -> executeTapWithRecovery(spec, preAnalysis, languageCode)

            AutomationActionType.LONG_PRESS_ELEMENT -> {
                if (!backend.isAccessibilityConnected()) {
                    return permissionBlockedResult(spec.actionType, languageCode)
                }
                val res = backend.longClickTarget(
                    query = spec.targetDescription,
                    occurrenceIndex = spec.occurrenceIndex,
                    allowSensitiveConfirmed = !spec.requiresExplicitConfirmation
                )
                val post = waitForScreenToSettle(maxPolls = 2)
                val postFp = ScreenUnderstandingEngine.computeFingerprint(post)
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = res.success,
                    verified = res.success && ScreenUnderstandingEngine.verifyCondition(spec.verificationCondition, post, preAnalysis.uiFingerprint),
                    message = res.message,
                    matchedLabel = res.matchedLabel,
                    screenChanged = postFp != preAnalysis.uiFingerprint
                )
            }

            AutomationActionType.INPUT_TEXT,
            AutomationActionType.SEARCH_TEXT -> {
                if (!backend.isAccessibilityConnected()) {
                    return permissionBlockedResult(spec.actionType, languageCode)
                }
                val textToType = spec.queryOrText.ifBlank { spec.targetDescription }
                val submit = spec.actionType == AutomationActionType.SEARCH_TEXT || spec.secondaryValue == "submit"
                val res = backend.inputText(text = textToType, fieldHint = spec.targetDescription.takeIf { it != textToType }, submit = submit)
                if (res.success && spec.actionType == AutomationActionType.SEARCH_TEXT) {
                    contextTracker.recordSearchContext(preAnalysis.foregroundPackage, textToType, spec.actionType)
                }
                val post = waitForScreenToSettle(maxPolls = 3)
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = res.success,
                    verified = res.success && ScreenUnderstandingEngine.verifyCondition(spec.verificationCondition, post, preAnalysis.uiFingerprint),
                    message = res.message,
                    screenChanged = ScreenUnderstandingEngine.computeFingerprint(post) != preAnalysis.uiFingerprint
                )
            }

            AutomationActionType.SCROLL_VERTICAL,
            AutomationActionType.SCROLL_HORIZONTAL,
            AutomationActionType.SWIPE -> {
                if (!backend.isAccessibilityConnected()) {
                    return permissionBlockedResult(spec.actionType, languageCode)
                }
                val dir = spec.secondaryValue.ifBlank { spec.targetDescription.ifBlank { "down" } }
                val res = backend.scroll(dir)
                val post = waitForScreenToSettle(maxPolls = 2)
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = res.success,
                    verified = res.success && ScreenUnderstandingEngine.computeFingerprint(post) != preAnalysis.uiFingerprint,
                    message = res.message,
                    executedMethod = AutomationExecutionMethod.ACCESSIBILITY_GESTURE,
                    screenChanged = ScreenUnderstandingEngine.computeFingerprint(post) != preAnalysis.uiFingerprint
                )
            }

            AutomationActionType.GO_BACK -> {
                if (!backend.isAccessibilityConnected()) {
                    return permissionBlockedResult(spec.actionType, languageCode)
                }
                val ok = backend.goBack()
                val post = waitForScreenToSettle(maxPolls = 2)
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = if (ok) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
                    success = ok,
                    verified = ok && ScreenUnderstandingEngine.computeFingerprint(post) != preAnalysis.uiFingerprint,
                    message = if (ok) "Navigated back." else "Could not navigate back.",
                    executedMethod = AutomationExecutionMethod.SYSTEM_GLOBAL_ACTION,
                    screenChanged = ScreenUnderstandingEngine.computeFingerprint(post) != preAnalysis.uiFingerprint
                )
            }

            AutomationActionType.DETECT_DIALOG -> {
                val dlg = preAnalysis.detectedDialog
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = true,
                    message = if (dlg != null) {
                        "Dialog visible: '${dlg.title}' with buttons ${dlg.buttons.joinToString(", ")}."
                    } else {
                        "No modal dialog detected on screen."
                    },
                    metadata = mapOf("dialog_visible" to (dlg != null).toString())
                )
            }

            AutomationActionType.DISMISS_SAFE_DIALOG -> dismissSafeDialogIfPresent(preAnalysis)

            AutomationActionType.READ_VISIBLE_TEXT -> {
                val summary = preSnapshot?.visibleTexts?.take(20)?.joinToString(" | ").orEmpty()
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = if (summary.isNotBlank()) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.UNAVAILABLE,
                    success = summary.isNotBlank(),
                    verified = summary.isNotBlank(),
                    message = summary.ifBlank { "No visible text detected on screen." }
                )
            }

            AutomationActionType.SEEK_MEDIA -> {
                if (!backend.isAccessibilityConnected()) {
                    return permissionBlockedResult(spec.actionType, languageCode)
                }
                val fraction = (spec.numericValue?.toFloat()?.div(100f)) ?: 0.5f
                val res = backend.seekSlider(fraction)
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = res.success,
                    verified = res.success,
                    message = res.message,
                    executedMethod = AutomationExecutionMethod.ACCESSIBILITY_GESTURE
                )
            }

            AutomationActionType.OPEN_UNINSTALL_FLOW -> {
                val res = backend.openUninstallFlow(spec.targetAppPackage.ifBlank { spec.targetAppName })
                AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = res.success,
                    verified = res.success,
                    message = res.message,
                    executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                    screenChanged = res.success
                )
            }

            AutomationActionType.RECOVER_SCREEN -> {
                val dismissed = dismissSafeDialogIfPresent(preAnalysis)
                if (dismissed.success && dismissed.screenChanged) {
                    dismissed
                } else if (backend.isAccessibilityConnected() && backend.goBack()) {
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = true,
                        message = "Recovered from unexpected screen via Back.",
                        executedMethod = AutomationExecutionMethod.SYSTEM_GLOBAL_ACTION,
                        screenChanged = true
                    )
                } else {
                    AutomationActionResult(
                        actionType = spec.actionType,
                        status = ToolExecutionStatus.FAILED,
                        success = false,
                        message = "Could not automatically recover from the current screen."
                    )
                }
            }

            else -> executeTapWithRecovery(spec, preAnalysis, languageCode)
        }

        if (!isReadOnly && result.success) {
            idempotencyGuard.recordExecution(dedupKey)
        }
        return result
    }

    // =========================================================================
    // INSTAGRAM FULL UI AUTOMATION WORKFLOW (Section 3)
    // =========================================================================

    private suspend fun executeInstagramWorkflow(
        plan: AutomationPlan.InstagramWorkflow,
        languageCode: String?
    ): AutomationActionResult {
        val igPackage = "com.instagram.android"

        // Step 1: Open Instagram if requested or not currently in foreground
        val currentPkg = backend.currentForegroundPackage()
        val alreadyInInstagram = currentPkg.contains("instagram", ignoreCase = true)
        if (plan.openAppFirst || !alreadyInInstagram) {
            val launched = backend.launchApp("Instagram", igPackage)
            if (!launched) {
                return AutomationActionResult(
                    actionType = AutomationActionType.OPEN_APP,
                    status = ToolExecutionStatus.NOT_FOUND,
                    success = false,
                    message = AutomationVoiceFeedback.pick(
                        languageCode,
                        english = "Instagram does not appear to be installed on this device.",
                        hindi = "इस फ़ोन में इंस्टाग्राम इंस्टॉल नहीं मिला।",
                        hinglish = "Is phone par Instagram installed nahi mila."
                    )
                )
            }
            contextTracker.recordAppContext(igPackage, "Instagram", ObservedScreenKind.HOME_FEED, AutomationActionType.OPEN_APP)
            // Pure "Instagram kholo" finishes cleanly here
            if (plan.searchQuery.isNullOrBlank() &&
                plan.followAction == FollowDirective.NONE &&
                !plan.likeCurrentContent &&
                !plan.openFollowers &&
                !plan.openOwnProfile &&
                !plan.playReel &&
                !plan.nextReel
            ) {
                waitForScreenToSettle(listOf("instagram"), maxPolls = 3)
                return AutomationActionResult(
                    actionType = AutomationActionType.OPEN_APP,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = true,
                    message = AutomationVoiceFeedback.openingApp("Instagram", languageCode),
                    executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                    screenChanged = true
                )
            }
        }

        if (!backend.isAccessibilityConnected()) {
            return permissionBlockedResult(AutomationActionType.NAVIGATE_SCREEN, languageCode)
        }

        // Step 2: Observe Instagram state & dismiss any benign overlay popup ("Not now")
        var snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 5)
        dismissSafeDialogIfPresent(ScreenUnderstandingEngine.analyze(snapshot))
        snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 2)

        if (snapshot != null && ScreenPrivacyGuard.isSensitivePackage(snapshot.foregroundPackage)) {
            return AutomationActionResult(
                actionType = AutomationActionType.NAVIGATE_SCREEN,
                status = ToolExecutionStatus.UNSUPPORTED,
                success = false,
                message = AutomationVoiceFeedback.protectedScreenBlocked(languageCode)
            )
        }

        // Quick Instagram Actions: Next Reel / Play Reel / Own Profile / Followers
        if (plan.nextReel) {
            val swipe = backend.scroll("down")
            return AutomationActionResult(
                actionType = AutomationActionType.SWIPE,
                status = swipe.status,
                success = swipe.success,
                verified = swipe.success,
                message = if (swipe.success) {
                    AutomationVoiceFeedback.pick(languageCode, "Switched to the next reel.", "अगली रील चला दी है।", "Next reel chala di.")
                } else swipe.message,
                executedMethod = AutomationExecutionMethod.ACCESSIBILITY_GESTURE,
                screenChanged = swipe.success
            )
        }

        if (plan.playReel) {
            val reelTap = tapFirstMatchingLabel(listOf("Reels", "Reel", "Play"))
            return AutomationActionResult(
                actionType = AutomationActionType.SELECT_TAB,
                status = reelTap.status,
                success = reelTap.success,
                verified = reelTap.success,
                message = if (reelTap.success) {
                    AutomationVoiceFeedback.pick(languageCode, "Opened Reels.", "रील्स खोल दिया है।", "Reels chala diya.")
                } else reelTap.message,
                matchedLabel = reelTap.matchedLabel,
                screenChanged = reelTap.success
            )
        }

        if (plan.openOwnProfile) {
            val profileTap = tapFirstMatchingLabel(listOf("Profile", "Your profile"))
            return AutomationActionResult(
                actionType = AutomationActionType.SELECT_TAB,
                status = profileTap.status,
                success = profileTap.success,
                verified = profileTap.success,
                message = if (profileTap.success) {
                    AutomationVoiceFeedback.pick(languageCode, "Opened your Instagram profile.", "आपका इंस्टाग्राम प्रोफ़ाइल खोल दिया है।", "Instagram profile par aa gaye.")
                } else profileTap.message,
                screenChanged = profileTap.success
            )
        }

        // Steps 3–11: Search & Profile Selection when a searchQuery is provided
        val query = plan.searchQuery?.trim().orEmpty()
        var resolvedProfileName = query.ifBlank { contextTracker.current().selectedProfileName.orEmpty() }
        if (query.isNotBlank()) {
            // Step 3–4: Locate Search/Explore tab & search input
            val alreadyHasSearchBox = snapshot?.editableFields?.any {
                it.contains("search", ignoreCase = true)
            } == true
            if (!alreadyHasSearchBox) {
                val searchNav = tapFirstMatchingLabel(listOf("Search and explore", "Search", "Explore"))
                if (!searchNav.success) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.NAVIGATE_SCREEN,
                        status = ToolExecutionStatus.NOT_FOUND,
                        success = false,
                        message = "Could not locate Instagram's Search tab on the current screen."
                    )
                }
                snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 4)
                // On Explore, tap the top Search bar to focus the EditText
                if (snapshot?.editableFields?.isEmpty() != false) {
                    tapFirstMatchingLabel(listOf("Search", "Search with Meta AI", "Search Instagram"))
                    snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 3)
                }
            }

            // Step 5–6: Enter target query into search field
            val typed = backend.inputText(text = query, fieldHint = "Search", submit = true)
            if (!typed.success) {
                return AutomationActionResult(
                    actionType = AutomationActionType.INPUT_TEXT,
                    status = typed.status,
                    success = false,
                    message = "Opened Instagram Search, but could not type '$query' (${typed.message})."
                )
            }
            contextTracker.recordSearchContext(igPackage, query)

            // Step 7: Wait for search results to load (bounded settle loop)
            snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 6)
            if (snapshot == null) {
                return AutomationActionResult(
                    actionType = AutomationActionType.SEARCH_TEXT,
                    status = ToolExecutionStatus.UNAVAILABLE,
                    success = false,
                    message = "Could not observe Instagram search results after typing '$query'."
                )
            }

            // Step 8–9: Analyze visible results & prevent blindly following ambiguous profiles
            val selection = ScreenUnderstandingEngine.selectBestInstagramProfile(
                query = query,
                snapshot = snapshot,
                preferredHandleHint = plan.preferredUsernameHint
            )
            when (selection) {
                is ProfileSelectionOutcome.NotFound -> {
                    return AutomationActionResult(
                        actionType = AutomationActionType.SELECT_ITEM,
                        status = ToolExecutionStatus.NOT_FOUND,
                        success = false,
                        message = AutomationVoiceFeedback.profileNotFound(query, languageCode)
                    )
                }
                is ProfileSelectionOutcome.Ambiguous -> {
                    val options = selection.candidates.map { it.displayLabel }
                    return AutomationActionResult(
                        actionType = AutomationActionType.SELECT_ITEM,
                        status = ToolExecutionStatus.AMBIGUOUS_TARGET,
                        success = false,
                        message = selection.prompt,
                        clarificationPrompt = selection.prompt,
                        clarificationOptions = options
                    )
                }
                is ProfileSelectionOutcome.Selected -> {
                    // Step 10: Open the selected profile
                    val openProfile = backend.clickTarget(
                        query = selection.candidate.displayLabel,
                        occurrenceIndex = 0,
                        allowSensitiveConfirmed = false
                    )
                    if (!openProfile.success) {
                        return AutomationActionResult(
                            actionType = AutomationActionType.SELECT_ITEM,
                            status = openProfile.status,
                            success = false,
                            message = "Found '${selection.candidate.displayLabel}' in search results, but could not open the profile."
                        )
                    }
                    snapshot = waitForScreenToSettle(listOf("instagram"), maxPolls = 5)
                    resolvedProfileName = selection.candidate.displayLabel

                    // Step 11: Verify opened profile matches intended target
                    val verifiedProfile = snapshot != null &&
                        ScreenUnderstandingEngine.profileScreenMatchesTarget(query, snapshot)
                    contextTracker.recordProfileContext(
                        packageName = igPackage,
                        profileName = resolvedProfileName,
                        profileHandle = selection.candidate.usernameHint,
                        actionType = AutomationActionType.SELECT_ITEM
                    )

                    if (!verifiedProfile && plan.followAction != FollowDirective.NONE) {
                        return AutomationActionResult(
                            actionType = AutomationActionType.VERIFY_ACTION,
                            status = ToolExecutionStatus.FAILED,
                            success = false,
                            message = "Opened a profile, but could not verify it matches '$query' before following."
                        )
                    }

                    // If user ONLY asked to search (no follow/unfollow/followers/like), we're done!
                    if (plan.followAction == FollowDirective.NONE && !plan.openFollowers && !plan.likeCurrentContent) {
                        return AutomationActionResult(
                            actionType = AutomationActionType.SELECT_ITEM,
                            status = ToolExecutionStatus.EXECUTED,
                            success = true,
                            verified = verifiedProfile,
                            message = AutomationVoiceFeedback.pick(
                                languageCode,
                                english = "Opened $resolvedProfileName's profile on Instagram.",
                                hindi = "इंस्टाग्राम पर $resolvedProfileName का प्रोफ़ाइल खोल दिया है।",
                                hinglish = "Instagram par $resolvedProfileName ka profile khol diya."
                            ),
                            matchedLabel = resolvedProfileName,
                            screenChanged = true
                        )
                    }
                }
            }
        }

        // Open Followers list on active profile
        if (plan.openFollowers) {
            val followersTap = tapFirstMatchingLabel(listOf("followers", "Followers"))
            return AutomationActionResult(
                actionType = AutomationActionType.TAP_ELEMENT,
                status = followersTap.status,
                success = followersTap.success,
                verified = followersTap.success,
                message = if (followersTap.success) {
                    AutomationVoiceFeedback.pick(languageCode, "Opened followers list.", "फॉलोअर्स लिस्ट खोल दी है।", "Followers list khol di.")
                } else followersTap.message,
                screenChanged = followersTap.success
            )
        }

        // Like current Instagram post/reel (state-aware: never toggle existing Like off)
        if (plan.likeCurrentContent) {
            val latest = backend.captureScreenTree()
            val likeState = latest?.let { ScreenUnderstandingEngine.inspectLikeState(it) } ?: BinaryUiState.UNKNOWN
            if (likeState == BinaryUiState.ACTIVE) {
                return AutomationActionResult(
                    actionType = AutomationActionType.LIKE_CONTENT,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = true,
                    message = AutomationVoiceFeedback.alreadyLiked(languageCode)
                )
            }
            val dedupKey = ActionIdempotencyGuard.keyFor("instagram_like", resolvedProfileName.ifBlank { "post" })
            if (idempotencyGuard.isDuplicate(dedupKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
                return AutomationActionResult(
                    actionType = AutomationActionType.LIKE_CONTENT,
                    status = ToolExecutionStatus.CANCELLED,
                    success = false,
                    message = "Prevented duplicate Like tap."
                )
            }
            val tapped = tapFirstMatchingLabel(listOf("Like"))
            if (!tapped.success) {
                return AutomationActionResult(
                    actionType = AutomationActionType.LIKE_CONTENT,
                    status = tapped.status,
                    success = false,
                    message = "Could not find the Like button on this Instagram screen."
                )
            }
            idempotencyGuard.recordExecution(dedupKey)
            val after = waitForScreenToSettle(listOf("instagram"), maxPolls = 2)
            val verifiedLiked = after != null && ScreenUnderstandingEngine.inspectLikeState(after) == BinaryUiState.ACTIVE
            return AutomationActionResult(
                actionType = AutomationActionType.LIKE_CONTENT,
                status = ToolExecutionStatus.EXECUTED,
                success = true,
                verified = verifiedLiked,
                message = AutomationVoiceFeedback.likedContent(languageCode),
                screenChanged = true
            )
        }

        // Steps 12–16: Follow / Unfollow with state verification & already-following protection
        if (plan.followAction != FollowDirective.NONE) {
            val latest = snapshot ?: backend.captureScreenTree()
            if (latest == null) {
                return AutomationActionResult(
                    actionType = AutomationActionType.FOLLOW_ACCOUNT,
                    status = ToolExecutionStatus.UNAVAILABLE,
                    success = false,
                    message = "Could not inspect the Instagram profile screen."
                )
            }
            val currentState = ScreenUnderstandingEngine.inspectFollowState(latest)

            if (plan.followAction == FollowDirective.FOLLOW) {
                if (currentState == BinaryUiState.ACTIVE || currentState == BinaryUiState.PENDING) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = true,
                        message = AutomationVoiceFeedback.alreadyFollowing(languageCode)
                    )
                }

                val followDedupKey = ActionIdempotencyGuard.keyFor("instagram_follow", resolvedProfileName.ifBlank { "current_profile" })
                if (idempotencyGuard.isDuplicate(followDedupKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.CANCELLED,
                        success = false,
                        message = "Prevented duplicate Follow tap on retry."
                    )
                }

                val tapFollow = tapFirstMatchingLabel(listOf("Follow", "Follow Back"))
                if (!tapFollow.success) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = tapFollow.status,
                        success = false,
                        message = "Could not find the Follow button on this profile."
                    )
                }
                idempotencyGuard.recordExecution(followDedupKey)

                // Step 14–15: Re-observe and verify Follow changed to Following or Requested
                val afterFollow = waitForScreenToSettle(listOf("instagram"), maxPolls = 4)
                val postState = afterFollow?.let { ScreenUnderstandingEngine.inspectFollowState(it) } ?: BinaryUiState.UNKNOWN
                return when (postState) {
                    BinaryUiState.ACTIVE -> AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = true,
                        message = AutomationVoiceFeedback.followedProfile(resolvedProfileName, languageCode),
                        matchedLabel = "Following",
                        screenChanged = true
                    )
                    BinaryUiState.PENDING -> AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = true,
                        message = AutomationVoiceFeedback.followRequested(resolvedProfileName, languageCode),
                        matchedLabel = "Requested",
                        screenChanged = true
                    )
                    else -> AutomationActionResult(
                        actionType = AutomationActionType.FOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.FAILED,
                        success = false,
                        verified = false,
                        message = "Tapped Follow, but could not verify that the button changed to Following or Requested."
                    )
                }
            } else {
                // UNFOLLOW
                if (currentState == BinaryUiState.INACTIVE) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.UNFOLLOW_ACCOUNT,
                        status = ToolExecutionStatus.EXECUTED,
                        success = true,
                        verified = true,
                        message = AutomationVoiceFeedback.pick(
                            languageCode,
                            english = "You are not currently following this account.",
                            hindi = "आप इस अकाउंट को फॉलो नहीं कर रहे हैं।",
                            hinglish = "Ye account pehle se unfollowed hai."
                        )
                    )
                }
                val tapFollowing = tapFirstMatchingLabel(listOf("Following", "Requested"))
                if (!tapFollowing.success) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.UNFOLLOW_ACCOUNT,
                        status = tapFollowing.status,
                        success = false,
                        message = "Could not find the Following button to unfollow."
                    )
                }
                waitForScreenToSettle(listOf("instagram"), maxPolls = 3)
                // Tap Instagram's bottom-sheet "Unfollow" option (explicitly requested by user)
                val confirmUnfollow = backend.clickTarget("Unfollow", occurrenceIndex = 0, allowSensitiveConfirmed = true)
                val after = waitForScreenToSettle(listOf("instagram"), maxPolls = 3)
                val verifiedUnfollowed = after != null && ScreenUnderstandingEngine.inspectFollowState(after) == BinaryUiState.INACTIVE
                return AutomationActionResult(
                    actionType = AutomationActionType.UNFOLLOW_ACCOUNT,
                    status = if (confirmUnfollow.success || verifiedUnfollowed) ToolExecutionStatus.EXECUTED else ToolExecutionStatus.FAILED,
                    success = confirmUnfollow.success || verifiedUnfollowed,
                    verified = verifiedUnfollowed,
                    message = if (verifiedUnfollowed) {
                        AutomationVoiceFeedback.unfollowedProfile(resolvedProfileName, languageCode)
                    } else {
                        "Opened unfollow menu; please confirm Unfollow on screen if prompted."
                    },
                    screenChanged = true
                )
            }
        }

        return AutomationActionResult(
            actionType = AutomationActionType.NAVIGATE_SCREEN,
            status = ToolExecutionStatus.EXECUTED,
            success = true,
            verified = true,
            message = AutomationVoiceFeedback.openingApp("Instagram", languageCode)
        )
    }

    // =========================================================================
    // YOUTUBE FULL UI AUTOMATION WORKFLOW (Section 4)
    // =========================================================================

    private suspend fun executeYouTubeWorkflow(
        plan: AutomationPlan.YouTubeWorkflow,
        languageCode: String?
    ): AutomationActionResult {
        val ytPackage = "com.google.android.youtube"
        val query = plan.searchQuery?.trim().orEmpty()

        // Step 1: Launch YouTube (or search directly via official YouTube search URI)
        val alreadyInYouTube = backend.currentForegroundPackage().contains("youtube", ignoreCase = true)
        if (query.isNotBlank()) {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val searchUrl = "https://www.youtube.com/results?search_query=$encodedQuery"
            val openedViaUri = backend.openUriInApp(searchUrl, ytPackage)
            if (!openedViaUri) {
                val launched = backend.launchApp("YouTube", ytPackage)
                if (!launched) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.OPEN_APP,
                        status = ToolExecutionStatus.NOT_FOUND,
                        success = false,
                        message = "Could not open YouTube on this device."
                    )
                }
                if (backend.isAccessibilityConnected()) {
                    waitForScreenToSettle(listOf("youtube"), maxPolls = 4)
                    tapFirstMatchingLabel(listOf("Search", "Search YouTube"))
                    waitForScreenToSettle(listOf("youtube"), maxPolls = 3)
                    backend.inputText(query, fieldHint = "Search", submit = true)
                }
            }
            contextTracker.recordSearchContext(ytPackage, query)
        } else if (plan.openAppFirst || (!alreadyInYouTube && plan.resultIndex > 1)) {
            val launched = backend.launchApp("YouTube", ytPackage)
            if (!launched) {
                return AutomationActionResult(
                    actionType = AutomationActionType.OPEN_APP,
                    status = ToolExecutionStatus.NOT_FOUND,
                    success = false,
                    message = "Could not open YouTube on this device."
                )
            }
            contextTracker.recordAppContext(ytPackage, "YouTube", ObservedScreenKind.HOME_FEED, AutomationActionType.OPEN_APP)
            if (!plan.autoPlay &&
                plan.playbackControl == MediaDirective.NONE &&
                !plan.likeVideo &&
                !plan.subscribeChannel &&
                !plan.enterFullscreen &&
                plan.seekToSeconds == null &&
                !plan.nextVideo &&
                plan.resultIndex == 1
            ) {
                return AutomationActionResult(
                    actionType = AutomationActionType.OPEN_APP,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = true,
                    message = AutomationVoiceFeedback.openingApp("YouTube", languageCode),
                    executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                    screenChanged = true
                )
            }
        }

        if (!backend.isAccessibilityConnected()) {
            return if (query.isNotBlank()) {
                AutomationActionResult(
                    actionType = AutomationActionType.SEARCH_TEXT,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = false,
                    message = AutomationVoiceFeedback.pick(
                        languageCode,
                        english = "Opened YouTube search for '$query'. Enable Accessibility permission to play, like, or subscribe automatically.",
                        hindi = "'$query' के लिए यूट्यूब सर्च खोल दिया है। ऑटोमैटिक प्ले या लाइक के लिए एक्सेसिबिलिटी परमिशन ऑन करें।",
                        hinglish = "'$query' ka YouTube search khol diya. Auto-play, like ya subscribe ke liye Accessibility permission enable karni hogi."
                    ),
                    missingPermission = "accessibility"
                )
            } else {
                permissionBlockedResult(AutomationActionType.MEDIA_PLAY_PAUSE, languageCode)
            }
        }

        val completedSteps = mutableListOf<String>()
        var snapshot = waitForScreenToSettle(listOf("youtube", "chrome", "browser"), maxPolls = 6)
        dismissSafeDialogIfPresent(ScreenUnderstandingEngine.analyze(snapshot))

        // Steps 5–10: Select & play video result (either best match for query or Nth result)
        if ((query.isNotBlank() && plan.autoPlay) || plan.resultIndex > 1) {
            val activeSnapshot = snapshot ?: backend.captureScreenTree()
            val pickedVideo = activeSnapshot?.let {
                ScreenUnderstandingEngine.selectYouTubeVideoResult(
                    query = query.ifBlank { contextTracker.current().lastSearchQuery.orEmpty() },
                    snapshot = it,
                    resultIndex = plan.resultIndex
                )
            }
            if (pickedVideo == null) {
                return AutomationActionResult(
                    actionType = AutomationActionType.SELECT_ITEM,
                    status = ToolExecutionStatus.NOT_FOUND,
                    success = false,
                    message = "Could not find a matching video result on YouTube."
                )
            }

            val playKey = ActionIdempotencyGuard.keyFor("youtube_open_video", pickedVideo.titleLabel)
            if (!idempotencyGuard.isDuplicate(playKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
                val clickRes = backend.clickTarget(pickedVideo.titleLabel, occurrenceIndex = 0, allowSensitiveConfirmed = false)
                if (!clickRes.success) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.SELECT_ITEM,
                        status = clickRes.status,
                        success = false,
                        message = "Found '${pickedVideo.titleLabel}', but could not open it."
                    )
                }
                idempotencyGuard.recordExecution(playKey)
            }

            // Wait & verify playback started
            snapshot = waitForScreenToSettle(listOf("youtube"), maxPolls = 6)
            val playbackState = snapshot?.let { ScreenUnderstandingEngine.inspectPlaybackState(it) } ?: BinaryUiState.UNKNOWN
            val playerVisible = snapshot != null && (
                playbackState == BinaryUiState.ACTIVE ||
                    ScreenUnderstandingEngine.analyze(snapshot).screenKind == ObservedScreenKind.VIDEO_PLAYER ||
                    ScreenUnderstandingEngine.verifyCondition(
                        VerificationCondition.VisibleTextContainsAny(listOf("Pause video", "Like", "Subscribe", "Share", "Comments")),
                        snapshot
                    )
                )
            contextTracker.recordVideoContext(ytPackage, pickedVideo.titleLabel, actionType = AutomationActionType.SELECT_ITEM)

            if (!playerVisible) {
                return AutomationActionResult(
                    actionType = AutomationActionType.VERIFY_ACTION,
                    status = ToolExecutionStatus.FAILED,
                    success = false,
                    message = "Tapped '${pickedVideo.titleLabel}', but could not verify that video playback started."
                )
            }
            completedSteps += AutomationVoiceFeedback.playingVideo(query.ifBlank { pickedVideo.titleLabel.take(40) }, languageCode)
        }

        // Play / Pause / Resume controls on active video
        if (plan.playbackControl != MediaDirective.NONE) {
            val latest = snapshot ?: backend.captureScreenTree()
            val playingState = latest?.let { ScreenUnderstandingEngine.inspectPlaybackState(it) } ?: BinaryUiState.UNKNOWN
            when (plan.playbackControl) {
                MediaDirective.PAUSE -> {
                    if (playingState == BinaryUiState.INACTIVE) {
                        completedSteps += AutomationVoiceFeedback.pick(languageCode, "Video is already paused.", "वीडियो पहले से पॉज़ है।", "Video pehle se paused hai.")
                    } else {
                        val tapped = tapFirstMatchingLabel(listOf("Pause video", "Pause"))
                        if (!tapped.success) return AutomationActionResult(AutomationActionType.MEDIA_PLAY_PAUSE, tapped.status, false, message = "Could not locate Pause button on the video player.")
                        completedSteps += AutomationVoiceFeedback.pick(languageCode, "Paused the video.", "वीडियो पॉज़ कर दिया है।", "Video pause kar diya.")
                    }
                }
                MediaDirective.PLAY, MediaDirective.RESUME -> {
                    if (playingState == BinaryUiState.ACTIVE) {
                        completedSteps += AutomationVoiceFeedback.pick(languageCode, "Video is already playing.", "वीडियो पहले से चल रहा है।", "Video pehle se chal raha hai.")
                    } else {
                        val tapped = tapFirstMatchingLabel(listOf("Play video", "Play", "Resume"))
                        if (!tapped.success) return AutomationActionResult(AutomationActionType.MEDIA_PLAY_PAUSE, tapped.status, false, message = "Could not locate Play button on the video player.")
                        completedSteps += AutomationVoiceFeedback.pick(languageCode, "Resumed video playback.", "वीडियो फिर से चला दिया है।", "Video resume kar diya.")
                    }
                }
                MediaDirective.NONE -> Unit
            }
        }

        // Next Video
        if (plan.nextVideo) {
            val tapped = tapFirstMatchingLabel(listOf("Next video", "Next"))
            if (!tapped.success) {
                val swipe = backend.scroll("down")
                if (!swipe.success) return AutomationActionResult(AutomationActionType.MEDIA_PLAY_PAUSE, ToolExecutionStatus.NOT_FOUND, false, message = "Could not switch to the next video.")
            }
            completedSteps += AutomationVoiceFeedback.pick(languageCode, "Switched to the next video.", "अगला वीडियो चला दिया है।", "Agla video chala diya.")
        }

        // Fullscreen
        if (plan.enterFullscreen) {
            val tapped = tapFirstMatchingLabel(listOf("Enter full screen", "Full screen", "Fullscreen"))
            if (!tapped.success) {
                return AutomationActionResult(AutomationActionType.ENTER_FULLSCREEN, tapped.status, false, message = "Could not locate the Full Screen button.")
            }
            completedSteps += AutomationVoiceFeedback.pick(languageCode, "Entered full screen.", "फुल स्क्रीन कर दिया है।", "Full screen kar diya.")
        }

        // Timestamp Seek (e.g., "Video ko 10 minute par le jao")
        if (plan.seekToSeconds != null && plan.seekToSeconds > 0) {
            val latest = backend.captureScreenTree()
            val totalSeconds = latest?.let { extractVideoDurationSeconds(it) }
            val fraction = if (totalSeconds != null && totalSeconds > 0) {
                (plan.seekToSeconds.toFloat() / totalSeconds.toFloat()).coerceIn(0.02f, 0.98f)
            } else {
                // Conservative estimate when player duration text isn't exposed yet (assume 20-min episode baseline)
                (plan.seekToSeconds.toFloat() / 1200f).coerceIn(0.05f, 0.95f)
            }
            val seekRes = backend.seekSlider(fraction)
            if (!seekRes.success) {
                return AutomationActionResult(
                    actionType = AutomationActionType.SEEK_MEDIA,
                    status = seekRes.status,
                    success = false,
                    message = "Could not scrub the YouTube seek bar right now—tap the player once to show controls and try again."
                )
            }
            val mins = plan.seekToSeconds / 60
            val secs = plan.seekToSeconds % 60
            val formattedTime = if (secs == 0) "$mins minute" else "$mins:${"%02d".format(secs)}"
            completedSteps += AutomationVoiceFeedback.pick(
                languageCode,
                english = "Moved video to $formattedTime.",
                hindi = "वीडियो को $formattedTime पर सेट कर दिया है।",
                hinglish = "Video ko $formattedTime par le gaye."
            )
        }

        // State-Aware Like (NEVER toggles an existing Like off!)
        if (plan.likeVideo) {
            val latest = waitForScreenToSettle(listOf("youtube"), maxPolls = 2) ?: backend.captureScreenTree()
            val likeState = latest?.let { ScreenUnderstandingEngine.inspectLikeState(it) } ?: BinaryUiState.UNKNOWN
            if (likeState == BinaryUiState.ACTIVE) {
                completedSteps += AutomationVoiceFeedback.alreadyLiked(languageCode)
            } else {
                val likeKey = ActionIdempotencyGuard.keyFor("youtube_like", contextTracker.current().activeVideoTitle ?: "current")
                if (!idempotencyGuard.isDuplicate(likeKey, ActionIdempotencyGuard.UI_ACTION_WINDOW_MS)) {
                    val tapped = tapFirstMatchingLabel(listOf("like this video", "Like", "Like along with"))
                    if (!tapped.success) {
                        return AutomationActionResult(
                            actionType = AutomationActionType.LIKE_CONTENT,
                            status = tapped.status,
                            success = false,
                            message = "Could not find the Like button on this YouTube video."
                        )
                    }
                    idempotencyGuard.recordExecution(likeKey)
                    val afterLike = waitForScreenToSettle(listOf("youtube"), maxPolls = 3)
                    val verifiedLiked = afterLike != null && ScreenUnderstandingEngine.inspectLikeState(afterLike) == BinaryUiState.ACTIVE
                    if (!verifiedLiked && likeState == BinaryUiState.INACTIVE) {
                        return AutomationActionResult(
                            actionType = AutomationActionType.LIKE_CONTENT,
                            status = ToolExecutionStatus.FAILED,
                            success = false,
                            verified = false,
                            message = "Tapped Like, but could not verify that the video became liked."
                        )
                    }
                }
                completedSteps += AutomationVoiceFeedback.likedContent(languageCode)
            }
        }

        // State-Aware Subscribe (NEVER unsubscribes when user asked to Subscribe!)
        if (plan.subscribeChannel) {
            val latest = waitForScreenToSettle(listOf("youtube"), maxPolls = 2) ?: backend.captureScreenTree()
            val subState = latest?.let { ScreenUnderstandingEngine.inspectSubscribeState(it) } ?: BinaryUiState.UNKNOWN
            if (subState == BinaryUiState.ACTIVE) {
                completedSteps += AutomationVoiceFeedback.alreadySubscribed(languageCode)
            } else {
                val subKey = ActionIdempotencyGuard.keyFor("youtube_subscribe", contextTracker.current().activeChannelName ?: contextTracker.current().activeVideoTitle ?: "current")
                if (idempotencyGuard.isDuplicate(subKey, ActionIdempotencyGuard.SENSITIVE_WINDOW_MS)) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.SUBSCRIBE_CHANNEL,
                        status = ToolExecutionStatus.CANCELLED,
                        success = false,
                        message = "Prevented duplicate Subscribe tap."
                    )
                }
                // User explicitly requested Subscribe; pass allowSensitiveConfirmed = true for this exact user command
                val tapped = tapFirstMatchingLabel(listOf("Subscribe", "Subscribe to"), allowSensitiveConfirmed = true)
                if (!tapped.success) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.SUBSCRIBE_CHANNEL,
                        status = tapped.status,
                        success = false,
                        message = "Could not find the Subscribe button on this YouTube screen."
                    )
                }
                idempotencyGuard.recordExecution(subKey)

                // Handle optional notification-choice popup safely WITHOUT changing notification prefs
                val afterSub = waitForScreenToSettle(listOf("youtube"), maxPolls = 4)
                val postAnalysis = ScreenUnderstandingEngine.analyze(afterSub)
                if (postAnalysis.detectedDialog != null && !postAnalysis.detectedDialog.isSystemPermissionOrSecurity) {
                    dismissSafeDialogIfPresent(postAnalysis)
                }
                val finalSnap = backend.captureScreenTree()
                val verifiedSub = finalSnap != null && ScreenUnderstandingEngine.inspectSubscribeState(finalSnap) == BinaryUiState.ACTIVE
                if (!verifiedSub) {
                    return AutomationActionResult(
                        actionType = AutomationActionType.SUBSCRIBE_CHANNEL,
                        status = ToolExecutionStatus.FAILED,
                        success = false,
                        verified = false,
                        message = "Tapped Subscribe, but could not verify that the channel changed to Subscribed."
                    )
                }
                completedSteps += AutomationVoiceFeedback.subscribedChannel(languageCode)
            }
        }

        val finalMessage = completedSteps.joinToString(" ").ifBlank {
            AutomationVoiceFeedback.openingApp("YouTube", languageCode)
        }
        return AutomationActionResult(
            actionType = AutomationActionType.VERIFY_ACTION,
            status = ToolExecutionStatus.EXECUTED,
            success = true,
            verified = true,
            message = finalMessage,
            screenChanged = true
        )
    }

    // =========================================================================
    // SAFE DELETE, UNINSTALL & DESTRUCTIVE ACTION SAFEGUARDS (Section 8)
    // =========================================================================

    private suspend fun executeDestructiveWorkflow(
        plan: AutomationPlan.DestructiveWorkflow,
        languageCode: String?
    ): AutomationActionResult {
        // Irreversible or bulk operations ALWAYS require explicit user confirmation
        if (plan.isIrreversibleHighImpact && !plan.explicitUserConfirmed) {
            val prompt = AutomationVoiceFeedback.pick(
                languageCode,
                english = "This looks like an irreversible or bulk deletion ('${plan.targetName}'). Please confirm explicitly if you really want to proceed.",
                hindi = "यह एक स्थायी या बड़ा डिलीट एक्शन ('${plan.targetName}') है। आगे बढ़ने के लिए कृपया स्पष्ट रूप से कन्फर्म करें।",
                hinglish = "Ye permanent ya bada delete action lag raha hai ('${plan.targetName}'). Aage badhne ke liye please clear confirm karein."
            )
            return AutomationActionResult(
                actionType = AutomationActionType.SAFE_DELETE_TARGET,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                success = false,
                requiresConfirmation = true,
                confirmationPrompt = prompt,
                message = prompt
            )
        }

        if (plan.targetKind == DestructiveTargetKind.APP_UNINSTALL) {
            val res = backend.openUninstallFlow(plan.targetName)
            return AutomationActionResult(
                actionType = AutomationActionType.OPEN_UNINSTALL_FLOW,
                status = res.status,
                success = res.success,
                verified = res.success,
                message = res.message,
                executedMethod = AutomationExecutionMethod.INTENT_LAUNCH,
                screenChanged = res.success
            )
        }

        // Targeted reversible file / photo / message delete: observe screen, verify target, tap Delete icon ONLY,
        // and leave final app/system confirmation dialog for the user whenever prompted!
        if (!backend.isAccessibilityConnected()) {
            return permissionBlockedResult(AutomationActionType.SAFE_DELETE_TARGET, languageCode)
        }
        val snapshot = backend.captureScreenTree()
        val analysis = ScreenUnderstandingEngine.analyze(snapshot)
        if (analysis.isSensitiveProtected) {
            return AutomationActionResult(
                actionType = AutomationActionType.SAFE_DELETE_TARGET,
                status = ToolExecutionStatus.UNSUPPORTED,
                success = false,
                message = AutomationVoiceFeedback.protectedScreenBlocked(languageCode)
            )
        }
        if (snapshot == null || snapshot.clickableItems.isEmpty()) {
            return AutomationActionResult(
                actionType = AutomationActionType.SAFE_DELETE_TARGET,
                status = ToolExecutionStatus.NOT_FOUND,
                success = false,
                message = "Open the exact ${plan.targetKind.name.lowercase(Locale.US)} you want to delete first so I can verify it safely."
            )
        }

        // Look for an explicit Delete / Trash / Move to Trash control on the verified active screen
        val hasDeleteControl = snapshot.clickableItems.any { label ->
            val lower = label.lowercase(Locale.US)
            lower == "delete" || lower == "move to trash" || lower == "trash" || lower == "bin" || lower == "move to bin"
        }
        if (!hasDeleteControl) {
            return AutomationActionResult(
                actionType = AutomationActionType.SAFE_DELETE_TARGET,
                status = ToolExecutionStatus.NOT_FOUND,
                success = false,
                message = "Could not find a Delete button for the active ${plan.targetKind.name.lowercase(Locale.US)}. Select it on screen first."
            )
        }

        // Tap the reversible Trash / Delete trigger to bring up the app's native confirmation step;
        // do NOT auto-confirm final permanent deletion dialogs without explicit user approval.
        val tapDelete = tapFirstMatchingLabel(
            labels = listOf("Move to trash", "Move to bin", "Trash", "Delete"),
            allowSensitiveConfirmed = plan.explicitUserConfirmed
        )
        if (tapDelete.status == ToolExecutionStatus.CONFIRMATION_REQUIRED) {
            val confirmMsg = AutomationVoiceFeedback.pick(
                languageCode,
                english = "Found the Delete option for this ${plan.targetKind.name.lowercase(Locale.US)}. Confirm if you want me to tap Delete.",
                hindi = "इस ${plan.targetKind.name.lowercase(Locale.US)} के लिए डिलीट बटन मिल गया है। क्या मैं डिलीट दबाऊँ?",
                hinglish = "Is ${plan.targetKind.name.lowercase(Locale.US)} ka Delete button mil gaya hai. Confirm karein agar delete dabana hai."
            )
            return AutomationActionResult(
                actionType = AutomationActionType.SAFE_DELETE_TARGET,
                status = ToolExecutionStatus.CONFIRMATION_REQUIRED,
                success = false,
                requiresConfirmation = true,
                confirmationPrompt = confirmMsg,
                message = confirmMsg
            )
        }
        val post = waitForScreenToSettle(maxPolls = 3)
        val postDialog = ScreenUnderstandingEngine.analyze(post).detectedDialog
        val msg = if (postDialog != null && postDialog.isDestructiveConfirmation) {
            AutomationVoiceFeedback.pick(
                languageCode,
                english = "Opened the deletion confirmation dialog. Please confirm on screen to finish deleting safely.",
                hindi = "डिलीट कन्फर्मेशन डायलॉग खुल गया है। सुरक्षित रूप से पूरा करने के लिए स्क्रीन पर कन्फर्म करें।",
                hinglish = "Delete confirmation popup khul gaya hai. Complete karne ke liye screen par confirm kar dein."
            )
        } else if (tapDelete.success) {
            AutomationVoiceFeedback.pick(
                languageCode,
                english = "Moved the selected ${plan.targetKind.name.lowercase(Locale.US)} to trash.",
                hindi = "चुनी हुई ${plan.targetKind.name.lowercase(Locale.US)} को ट्रैश में भेज दिया है।",
                hinglish = "Selected ${plan.targetKind.name.lowercase(Locale.US)} delete/trash kar diya."
            )
        } else {
            tapDelete.message
        }
        return AutomationActionResult(
            actionType = AutomationActionType.SAFE_DELETE_TARGET,
            status = tapDelete.status,
            success = tapDelete.success,
            verified = tapDelete.success,
            message = msg,
            screenChanged = tapDelete.success
        )
    }

    // =========================================================================
    // GENERIC STEP LOOP & RESILIENT HELPERS
    // =========================================================================

    private suspend fun executeGenericSteps(
        steps: List<AutomationActionSpec>,
        languageCode: String?
    ): AutomationActionResult {
        var lastResult = AutomationActionResult(
            actionType = AutomationActionType.VERIFY_ACTION,
            status = ToolExecutionStatus.FAILED,
            success = false,
            message = "No automation steps were planned."
        )
        for (step in steps) {
            lastResult = executeStep(step, languageCode)
            if (!lastResult.success) return lastResult
        }
        return lastResult
    }

    private suspend fun executeTapWithRecovery(
        spec: AutomationActionSpec,
        preAnalysis: ScreenStateAnalysis,
        languageCode: String?
    ): AutomationActionResult {
        if (!backend.isAccessibilityConnected()) {
            return permissionBlockedResult(spec.actionType, languageCode)
        }

        val maxAttempts = (spec.retryPolicy.maxRetries + 1).coerceIn(1, 3)
        var lastResult: com.example.services.device.AccessibilityActionResult? = null
        var scrollsPerformed = 0
        var latestFingerprint = preAnalysis.uiFingerprint

        for (attempt in 0 until maxAttempts) {
            val res = backend.clickTarget(
                query = spec.targetDescription,
                occurrenceIndex = spec.occurrenceIndex,
                allowSensitiveConfirmed = !spec.requiresExplicitConfirmation
            )
            lastResult = res
            if (res.success) {
                val post = waitForScreenToSettle(maxPolls = 3)
                val postFp = ScreenUnderstandingEngine.computeFingerprint(post)
                val verified = ScreenUnderstandingEngine.verifyCondition(spec.verificationCondition, post, latestFingerprint)
                return AutomationActionResult(
                    actionType = spec.actionType,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = verified,
                    message = res.message,
                    executedMethod = AutomationExecutionMethod.ACCESSIBILITY_NODE,
                    screenChanged = postFp != latestFingerprint,
                    matchedLabel = res.matchedLabel
                )
            }

            // Never retry hard-blocked, ambiguous, or confirmation-required targets blindly
            if (res.status == ToolExecutionStatus.CONFIRMATION_REQUIRED ||
                res.status == ToolExecutionStatus.AMBIGUOUS_TARGET ||
                res.status == ToolExecutionStatus.UNSUPPORTED ||
                res.status == ToolExecutionStatus.PERMISSION_REQUIRED
            ) {
                return AutomationActionResult(
                    actionType = spec.actionType,
                    status = res.status,
                    success = false,
                    message = res.message,
                    matchedLabel = res.matchedLabel,
                    clarificationOptions = res.candidates,
                    requiresConfirmation = res.status == ToolExecutionStatus.CONFIRMATION_REQUIRED,
                    confirmationPrompt = if (res.status == ToolExecutionStatus.CONFIRMATION_REQUIRED) res.message else null
                )
            }

            // Target not found: try scrolling if policy permits and it is safe
            if (res.status == ToolExecutionStatus.NOT_FOUND &&
                spec.retryPolicy.scrollOnNotFound &&
                scrollsPerformed < spec.retryPolicy.maxScrollAttempts
            ) {
                backend.scroll("down")
                scrollsPerformed++
                val scrolledSnap = waitForScreenToSettle(maxPolls = 2)
                latestFingerprint = ScreenUnderstandingEngine.computeFingerprint(scrolledSnap)
                continue
            }

            if (attempt < maxAttempts - 1) {
                delay(spec.retryPolicy.retryDelayMs)
            }
        }

        // Dynamic Visual / OCR fallback ONLY when Accessibility lookup failed on an unchanged non-sensitive screen
        val currentSnap = backend.captureScreenTree()
        val currentFp = ScreenUnderstandingEngine.computeFingerprint(currentSnap)
        val ocrMatch = backend.visualOcrFallback(spec.targetDescription, currentFp)
        if (ocrMatch != null) {
            // Re-verify screen hasn't changed before tapping fallback coordinates (never tap stale coordinates!)
            val verifyBeforeTapFp = ScreenUnderstandingEngine.computeFingerprint(backend.captureScreenTree())
            if (verifyBeforeTapFp == currentFp &&
                backend.tapNormalizedFallback(ocrMatch.normalizedCenterX, ocrMatch.normalizedCenterY)
            ) {
                val after = waitForScreenToSettle(maxPolls = 2)
                val afterFp = ScreenUnderstandingEngine.computeFingerprint(after)
                return AutomationActionResult(
                    actionType = spec.actionType,
                    status = ToolExecutionStatus.EXECUTED,
                    success = true,
                    verified = afterFp != currentFp,
                    message = "Located and tapped '${ocrMatch.label}' via visual screen analysis.",
                    executedMethod = AutomationExecutionMethod.OCR_VISUAL_FALLBACK,
                    screenChanged = afterFp != currentFp,
                    matchedLabel = ocrMatch.label
                )
            }
        }

        return AutomationActionResult(
            actionType = spec.actionType,
            status = lastResult?.status ?: ToolExecutionStatus.NOT_FOUND,
            success = false,
            message = lastResult?.message ?: "Could not find '${spec.targetDescription}' on screen."
        )
    }

    private fun tapFirstMatchingLabel(
        labels: List<String>,
        allowSensitiveConfirmed: Boolean = false
    ): com.example.services.device.AccessibilityActionResult {
        var last = com.example.services.device.AccessibilityActionResult(
            success = false,
            message = "Target element not found on screen.",
            status = ToolExecutionStatus.NOT_FOUND
        )
        for (label in labels) {
            val attempt = backend.clickTarget(
                query = label,
                occurrenceIndex = 0,
                allowSensitiveConfirmed = allowSensitiveConfirmed
            )
            if (attempt.success) return attempt
            if (attempt.status == ToolExecutionStatus.CONFIRMATION_REQUIRED ||
                attempt.status == ToolExecutionStatus.UNSUPPORTED
            ) {
                return attempt
            }
            last = attempt
        }
        return last
    }

    private suspend fun dismissSafeDialogIfPresent(analysis: ScreenStateAnalysis): AutomationActionResult {
        val dlg = analysis.detectedDialog ?: return AutomationActionResult(
            actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
            status = ToolExecutionStatus.EXECUTED,
            success = true,
            verified = true,
            message = "No blocking dialog present.",
            screenChanged = false
        )
        if (dlg.isSystemPermissionOrSecurity || dlg.isDestructiveConfirmation) {
            return AutomationActionResult(
                actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
                status = ToolExecutionStatus.UNSUPPORTED,
                success = false,
                message = "Skipped system permission or destructive dialog for safety."
            )
        }
        val safeLabel = dlg.safeDismissLabel ?: return AutomationActionResult(
            actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
            status = ToolExecutionStatus.NOT_FOUND,
            success = false,
            message = "No safe dismiss button found on dialog."
        )
        val res = backend.clickTarget(safeLabel, occurrenceIndex = 0, allowSensitiveConfirmed = false)
        if (res.success && stepDelayMs > 0L) delay(stepDelayMs)
        return AutomationActionResult(
            actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
            status = res.status,
            success = res.success,
            verified = res.success,
            message = if (res.success) "Dismissed optional popup '$safeLabel'." else res.message,
            screenChanged = res.success
        )
    }

    /**
     * Waits up to [maxPolls] intervals for loading indicators to clear and the target app
     * to appear in the foreground. Bounded so it can never hang or loop infinitely.
     */
    private suspend fun waitForScreenToSettle(
        expectedPackageKeywords: List<String> = emptyList(),
        maxPolls: Int = 4
    ): ScreenUiTreeSnapshot? {
        var latest: ScreenUiTreeSnapshot? = null
        val polls = maxPolls.coerceIn(1, 8)
        for (i in 0 until polls) {
            if (i > 0 && settlePollDelayMs > 0L) {
                delay(settlePollDelayMs)
            } else if (i == 0 && stepDelayMs > 0L) {
                delay(stepDelayMs)
            }
            val snap = backend.captureScreenTree()
            latest = snap
            val analysis = ScreenUnderstandingEngine.analyze(snap)
            val packageOk = expectedPackageKeywords.isEmpty() ||
                expectedPackageKeywords.any { kw -> analysis.foregroundPackage.contains(kw, ignoreCase = true) }
            if (snap != null && !analysis.isLoading && packageOk) {
                contextTracker.syncWithObservedScreen(snap, analysis)
                return snap
            }
        }
        latest?.let { contextTracker.syncWithObservedScreen(it, ScreenUnderstandingEngine.analyze(it)) }
        return latest
    }

    private fun extractVideoDurationSeconds(snapshot: ScreenUiTreeSnapshot): Int? {
        // Matches YouTube duration labels like "12:34 / 42:15" or "42 minutes 15 seconds"
        val combined = (snapshot.visibleTexts + snapshot.clickableItems).joinToString(" ")
        val slashMatch = Regex("\\d{1,2}:\\d{2}\\s*/\\s*(\\d{1,2}):(\\d{2})(?::(\\d{2}))?").find(combined)
        if (slashMatch != null) {
            val a = slashMatch.groupValues[1].toIntOrNull() ?: 0
            val b = slashMatch.groupValues[2].toIntOrNull() ?: 0
            val c = slashMatch.groupValues.getOrNull(3)?.toIntOrNull()
            return if (c != null) a * 3600 + b * 60 + c else a * 60 + b
        }
        return null
    }

    private fun permissionBlockedResult(
        actionType: AutomationActionType,
        languageCode: String?
    ): AutomationActionResult = AutomationActionResult(
        actionType = actionType,
        status = ToolExecutionStatus.PERMISSION_REQUIRED,
        success = false,
        message = AutomationVoiceFeedback.accessibilityRequired(languageCode),
        missingPermission = "accessibility"
    )
}
