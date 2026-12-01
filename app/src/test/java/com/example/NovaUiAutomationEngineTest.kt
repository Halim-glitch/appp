package com.example

import com.example.services.automation.ActionContextTracker
import com.example.services.automation.AutomationActionSpec
import com.example.services.automation.AutomationActionType
import com.example.services.automation.AutomationExecutionMethod
import com.example.services.automation.AutomationPlan
import com.example.services.automation.AutomationRetryPolicy
import com.example.services.automation.BinaryUiState
import com.example.services.automation.DestructiveTargetKind
import com.example.services.automation.FollowDirective
import com.example.services.automation.GenericAppAutomationEngine
import com.example.services.automation.MediaDirective
import com.example.services.automation.NaturalLanguageAutomationPlanner
import com.example.services.automation.ObservedScreenKind
import com.example.services.automation.ProfileSelectionOutcome
import com.example.services.automation.ScreenUnderstandingEngine
import com.example.services.automation.UiAutomationBackend
import com.example.services.automation.VerificationCondition
import com.example.services.automation.VisualTargetMatch
import com.example.services.device.AccessibilityActionResult
import com.example.services.device.ActionIdempotencyGuard
import com.example.services.device.ScreenUiElementSummary
import com.example.services.device.ScreenUiTreeSnapshot
import com.example.services.device.ToolExecutionStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM verification suite for NOVA's Observe -> Plan -> Act -> Verify -> Continue
 * Android UI Automation Engine (Section 14).
 *
 * Covers all 15 required test areas using a deterministic in-memory [FakeUiAutomationBackend]:
 * 1. Natural language command parsing (Hindi, Hinglish, English)
 * 2. Multi-step action planning (Instagram, YouTube, Settings combo, Destructive)
 * 3. Context resolution & app-switch / stale-screen invalidation
 * 4. Action idempotency deduplication
 * 5. UI target matching & ambiguous profile / Nth YouTube result selection
 * 6. Bounded retry handling, scroll-to-find, OCR visual fallback & stale-coordinate rejection
 * 7. Screen state transitions, UI fingerprinting & loading-screen settle waiting
 * 8. Post-action verification (Follow -> Following / Requested / Unverified failure)
 * 9. Failure recovery & benign dialog dismissal (refusing system permission dialogs)
 * 10. Permission handling (Accessibility missing -> localized PERMISSION_REQUIRED)
 * 11. Already-liked state protection (never unlikes)
 * 12. Already-following state protection (never unfollows)
 * 13. Already-subscribed protection + safe notification popup handling
 * 14. Destructive action safeguards (irreversible hard block, official uninstall flow)
 * 15. Protected banking/auth screen privacy block
 */
class NovaUiAutomationEngineTest {

    // -------------------------------------------------------------------------
    // Deterministic In-Memory Fake Backend for Observe -> Act -> Verify Tests
    // -------------------------------------------------------------------------
    private class FakeUiAutomationBackend(
        var accessibilityConnected: Boolean = true,
        initialSnapshot: ScreenUiTreeSnapshot? = null
    ) : UiAutomationBackend {

        val actionsLog = mutableListOf<String>()
        var currentSnapshot: ScreenUiTreeSnapshot? = initialSnapshot
        val queuedSnapshots = ArrayDeque<ScreenUiTreeSnapshot>()
        var onClickHook: ((query: String, occurrenceIndex: Int?, allowSensitiveConfirmed: Boolean) -> AccessibilityActionResult)? = null
        var onInputHook: ((text: String, fieldHint: String?, submit: Boolean) -> AccessibilityActionResult)? = null
        var onScrollHook: ((direction: String) -> AccessibilityActionResult)? = null
        var onSeekHook: ((progressFraction: Float) -> AccessibilityActionResult)? = null
        var onLaunchAppHook: ((appName: String, packageHint: String) -> Boolean)? = null
        var onOpenUriHook: ((uriString: String, packageHint: String) -> Boolean)? = null
        var onOpenSettingsHook: ((target: String) -> Boolean)? = null
        var onUninstallHook: ((target: String) -> AccessibilityActionResult)? = null
        var onVisualOcrHook: ((targetDescription: String, fingerprint: String) -> VisualTargetMatch?)? = null
        var onTapNormalizedHook: ((x: Float, y: Float) -> Boolean)? = null

        override fun isAccessibilityConnected(): Boolean = accessibilityConnected

        override fun currentForegroundPackage(): String =
            currentSnapshot?.foregroundPackage.orEmpty()

        override fun captureScreenTree(maxNodes: Int): ScreenUiTreeSnapshot? {
            if (!accessibilityConnected) return null
            if (queuedSnapshots.isNotEmpty()) {
                currentSnapshot = queuedSnapshots.removeFirst()
            }
            return currentSnapshot
        }

        override fun clickTarget(
            query: String,
            occurrenceIndex: Int?,
            allowSensitiveConfirmed: Boolean
        ): AccessibilityActionResult {
            actionsLog += "click:$query:${occurrenceIndex ?: -1}:$allowSensitiveConfirmed"
            onClickHook?.let { return it(query, occurrenceIndex, allowSensitiveConfirmed) }
            val snap = currentSnapshot ?: return AccessibilityActionResult(
                success = false,
                status = ToolExecutionStatus.UNAVAILABLE,
                message = "No screen"
            )
            val matches = snap.clickableItems.filter { it.equals(query, ignoreCase = true) }
                .ifEmpty { snap.clickableItems.filter { it.contains(query, ignoreCase = true) } }
            if (matches.isEmpty()) {
                return AccessibilityActionResult(
                    success = false,
                    status = ToolExecutionStatus.NOT_FOUND,
                    message = "Not found: $query"
                )
            }
            val chosen = matches.getOrNull(occurrenceIndex ?: 0) ?: matches.first()
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Clicked $chosen",
                matchedLabel = chosen
            )
        }

        override fun longClickTarget(
            query: String,
            occurrenceIndex: Int?,
            allowSensitiveConfirmed: Boolean
        ): AccessibilityActionResult {
            actionsLog += "longClick:$query"
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Long-clicked $query",
                matchedLabel = query
            )
        }

        override fun inputText(text: String, fieldHint: String?, submit: Boolean): AccessibilityActionResult {
            actionsLog += "input:$text:$fieldHint:$submit"
            onInputHook?.let { return it(text, fieldHint, submit) }
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Typed $text"
            )
        }

        override fun scroll(direction: String): AccessibilityActionResult {
            actionsLog += "scroll:$direction"
            onScrollHook?.let { return it(direction) }
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Scrolled $direction"
            )
        }

        override fun seekSlider(progressFraction: Float): AccessibilityActionResult {
            actionsLog += "seek:${(progressFraction * 100).toInt()}"
            onSeekHook?.let { return it(progressFraction) }
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Seeked to ${(progressFraction * 100).toInt()}%"
            )
        }

        override fun tapNormalizedFallback(xFraction: Float, yFraction: Float): Boolean {
            actionsLog += "tapNorm:$xFraction,$yFraction"
            return onTapNormalizedHook?.invoke(xFraction, yFraction) ?: true
        }

        override fun goBack(): Boolean {
            actionsLog += "back"
            return true
        }

        override suspend fun launchApp(appName: String, packageHint: String): Boolean {
            actionsLog += "launch:$appName:$packageHint"
            return onLaunchAppHook?.invoke(appName, packageHint) ?: true
        }

        override suspend fun openUriInApp(uriString: String, packageHint: String): Boolean {
            actionsLog += "uri:$uriString:$packageHint"
            return onOpenUriHook?.invoke(uriString, packageHint) ?: true
        }

        override suspend fun openSettingsTarget(target: String): Boolean {
            actionsLog += "settings:$target"
            return onOpenSettingsHook?.invoke(target) ?: true
        }

        override suspend fun openUninstallFlow(packageNameOrApp: String): AccessibilityActionResult {
            actionsLog += "uninstall:$packageNameOrApp"
            onUninstallHook?.let { return it(packageNameOrApp) }
            return AccessibilityActionResult(
                success = true,
                status = ToolExecutionStatus.EXECUTED,
                message = "Opened Android uninstall confirmation for $packageNameOrApp."
            )
        }

        override suspend fun visualOcrFallback(
            targetDescription: String,
            screenFingerprint: String
        ): VisualTargetMatch? {
            actionsLog += "ocr:$targetDescription:$screenFingerprint"
            return onVisualOcrHook?.invoke(targetDescription, screenFingerprint)
        }
    }

    private fun makeSnapshot(
        pkg: String,
        texts: List<String> = emptyList(),
        clickables: List<String> = emptyList(),
        editables: List<String> = emptyList(),
        scrollables: List<String> = emptyList(),
        elements: List<ScreenUiElementSummary> = emptyList(),
        isSensitive: Boolean = false
    ): ScreenUiTreeSnapshot {
        val mergedElements = if (elements.isNotEmpty()) {
            elements
        } else {
            clickables.mapIndexed { idx, label ->
                ScreenUiElementSummary(
                    text = label,
                    contentDescription = label,
                    viewId = "item_$idx",
                    className = "android.widget.Button",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    bounds = "0,${idx * 100},500,${(idx + 1) * 100}"
                )
            }
        }
        return ScreenUiTreeSnapshot(
            foregroundPackage = pkg,
            totalNodesScanned = mergedElements.size + texts.size,
            visibleTexts = texts.ifEmpty { clickables },
            clickableItems = clickables,
            editableFields = editables,
            scrollableContainers = scrollables,
            isSensitiveScreen = isSensitive,
            elements = mergedElements
        )
    }

    private fun newEngine(
        backend: FakeUiAutomationBackend,
        tracker: ActionContextTracker = ActionContextTracker(),
        guard: ActionIdempotencyGuard = ActionIdempotencyGuard()
    ): GenericAppAutomationEngine = GenericAppAutomationEngine(
        backend = backend,
        contextTracker = tracker,
        idempotencyGuard = guard,
        stepDelayMs = 1L,
        settlePollDelayMs = 1L
    )

    // -------------------------------------------------------------------------
    // 1 & 2. Natural Language Command Parsing & Multi-Step Planning
    // -------------------------------------------------------------------------
    @Test
    fun plannerParsesHindiHinglishEnglishInstagramYouTubeSettingsAndDestructiveCommands() {
        val tracker = ActionContextTracker()

        // Instagram multi-step: Open + Search + Follow
        val igPlan = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Instagram kholo, Rahul Sharma ko search karo aur follow karo.",
            contextTracker = tracker
        )
        assertTrue(igPlan is AutomationPlan.InstagramWorkflow)
        igPlan as AutomationPlan.InstagramWorkflow
        assertTrue(igPlan.openAppFirst)
        assertEquals("Rahul Sharma", igPlan.searchQuery)
        assertEquals(FollowDirective.FOLLOW, igPlan.followAction)
        assertTrue(igPlan.isMultiStep)

        // YouTube multi-step: Search + Auto-Play
        val ytPlan = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "CID ka latest episode search karke chalao.",
            contextTracker = tracker
        )
        assertTrue(ytPlan is AutomationPlan.YouTubeWorkflow)
        ytPlan as AutomationPlan.YouTubeWorkflow
        assertTrue(ytPlan.searchQuery?.contains("CID", ignoreCase = true) == true)
        assertTrue(ytPlan.autoPlay)

        // YouTube Nth result ("doosra video")
        val ytSecond = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Search results mein doosra video kholo.",
            contextTracker = tracker
        )
        assertTrue(ytSecond is AutomationPlan.YouTubeWorkflow)
        assertEquals(2, (ytSecond as AutomationPlan.YouTubeWorkflow).resultIndex)

        // YouTube seek timestamp ("10 minute par le jao")
        val ytSeek = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Video ko 10 minute par le jao.",
            contextTracker = tracker
        )
        assertTrue(ytSeek is AutomationPlan.YouTubeWorkflow)
        assertEquals(600, (ytSeek as AutomationPlan.YouTubeWorkflow).seekToSeconds)

        // Settings + Bluetooth combo
        val settingsCombo = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Settings kholo aur Bluetooth band karo.",
            contextTracker = tracker
        )
        assertTrue(settingsCombo is AutomationPlan.GenericSteps)
        val steps = (settingsCombo as AutomationPlan.GenericSteps).steps
        assertEquals(1, steps.size)
        assertEquals(AutomationActionType.TOGGLE_SETTING, steps[0].actionType)
        assertEquals("bluetooth", steps[0].queryOrText)
        assertEquals("off", steps[0].secondaryValue)

        // Irreversible bulk/account deletion -> flagged as high impact
        val bulkDelete = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Delete my account permanently",
            contextTracker = tracker
        )
        assertTrue(bulkDelete is AutomationPlan.DestructiveWorkflow)
        bulkDelete as AutomationPlan.DestructiveWorkflow
        assertEquals(DestructiveTargetKind.ACCOUNT_OR_BULK_DATA, bulkDelete.targetKind)
        assertTrue(bulkDelete.isIrreversibleHighImpact)

        // Official uninstall flow
        val uninstall = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Uninstall Telegram",
            contextTracker = tracker
        )
        assertTrue(uninstall is AutomationPlan.DestructiveWorkflow)
        assertEquals(DestructiveTargetKind.APP_UNINSTALL, (uninstall as AutomationPlan.DestructiveWorkflow).targetKind)
    }

    // -------------------------------------------------------------------------
    // 3. Context-Aware Follow-Up Resolution & App-Switch Invalidation
    // -------------------------------------------------------------------------
    @Test
    fun contextTrackerResolvesFollowUpPronounsAndInvalidatesOnAppSwitch() {
        var fakeTime = 1_000L
        val tracker = ActionContextTracker(ttlMs = 300_000L, clockMs = { fakeTime })

        // User searched and opened Rahul Sharma on Instagram
        tracker.recordProfileContext(
            packageName = "com.instagram.android",
            profileName = "Rahul Sharma",
            profileHandle = "rahul_sharma_official"
        )
        val igProfileSnap = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahul_sharma_official", "Rahul Sharma", "Posts", "Followers", "Following"),
            clickables = listOf("Follow", "Message")
        )
        val followFollowUp = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Isko follow karo",
            contextTracker = tracker,
            liveSnapshot = igProfileSnap
        )
        assertTrue(followFollowUp is AutomationPlan.InstagramWorkflow)
        assertEquals(FollowDirective.FOLLOW, (followFollowUp as AutomationPlan.InstagramWorkflow).followAction)

        // Now user switches to YouTube -> Instagram profile context MUST be invalidated
        val ytPlayerSnap = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("CID Latest Episode 2026", "Subscribe", "Share", "Comments"),
            clickables = listOf("Pause video", "Like", "Subscribe", "Next video")
        )
        val likeYouTubeFollowUp = NaturalLanguageAutomationPlanner.plan(
            rawCommand = "Ab isko like karo",
            contextTracker = tracker,
            liveSnapshot = ytPlayerSnap
        )
        assertTrue("Switching to YouTube must route 'Ab isko like karo' to YouTube", likeYouTubeFollowUp is AutomationPlan.YouTubeWorkflow)
        assertTrue((likeYouTubeFollowUp as AutomationPlan.YouTubeWorkflow).likeVideo)
        assertEquals(null, tracker.current().selectedProfileName)

        // TTL expiry clears stale context automatically
        fakeTime += 400_000L
        assertEquals("", tracker.current().activePackage)
    }

    // -------------------------------------------------------------------------
    // 4. Action Idempotency Guard
    // -------------------------------------------------------------------------
    @Test
    fun enginePreventsDuplicateTapWithinIdempotencyWindow() = runBlocking {
        var fakeNow = 50_000L
        val guard = ActionIdempotencyGuard(clockMs = { fakeNow })
        val backend = FakeUiAutomationBackend(
            initialSnapshot = makeSnapshot(
                pkg = "com.example.demo",
                texts = listOf("Confirm"),
                clickables = listOf("Confirm")
            )
        )
        val engine = newEngine(backend, guard = guard)
        val step = AutomationActionSpec(
            actionType = AutomationActionType.TAP_ELEMENT,
            targetDescription = "Confirm",
            queryOrText = "Confirm",
            retryPolicy = AutomationRetryPolicy.NO_RETRY
        )

        val first = engine.executeStep(step)
        assertTrue(first.success)

        // Immediate retry within window -> blocked cleanly
        fakeNow += 500L
        val second = engine.executeStep(step)
        assertFalse(second.success)
        assertEquals(ToolExecutionStatus.CANCELLED, second.status)
        assertEquals(1, backend.actionsLog.count { it.startsWith("click:Confirm") })
    }

    // -------------------------------------------------------------------------
    // 5. UI Target Matching: Ambiguous Profiles vs Exact Match & YouTube Nth Video
    // -------------------------------------------------------------------------
    @Test
    fun instagramProfileMatcherDetectsAmbiguityInsteadOfBlindFirstClick() {
        val ambiguousSnap = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("Rahul Sharma", "rahul.sharma.1", "Rahul Sharma", "rahul_sharma_2"),
            clickables = listOf(
                "rahul.sharma.1 Rahul Sharma · Creator",
                "rahul_sharma_2 Rahul Sharma · Designer"
            )
        )
        val ambiguous = ScreenUnderstandingEngine.selectBestInstagramProfile("Rahul Sharma", ambiguousSnap)
        assertTrue("Close tie must ask user clarification", ambiguous is ProfileSelectionOutcome.Ambiguous)
        assertEquals(2, (ambiguous as ProfileSelectionOutcome.Ambiguous).candidates.size)

        val exactSnap = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahulsharma", "Rahul Sharma"),
            clickables = listOf(
                "rahulsharma",
                "rahul_other_fanpage_99"
            )
        )
        val exact = ScreenUnderstandingEngine.selectBestInstagramProfile("rahulsharma", exactSnap)
        assertTrue(exact is ProfileSelectionOutcome.Selected)
        assertEquals("rahulsharma", (exact as ProfileSelectionOutcome.Selected).candidate.displayLabel)
    }

    @Test
    fun youTubeResultSelectorPicksSecondVideoWhenRequested() {
        val searchSnap = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("CID Latest Episode", "Filters"),
            clickables = listOf(
                "Search",
                "CID New Episode 1500 - Full Mystery Case - 45 minutes - SET India",
                "CID Special Episode 1501 - The Secret Vault - 42 minutes - SET India",
                "CID Classic Best Scene - 18 minutes - SonyLIV"
            )
        )
        val second = ScreenUnderstandingEngine.selectYouTubeVideoResult("CID", searchSnap, resultIndex = 2)
        assertNotNull(second)
        assertTrue(second!!.titleLabel.contains("1501"))
    }

    // -------------------------------------------------------------------------
    // 6. Scroll-to-Find, OCR Visual Fallback & Stale-Coordinate Rejection
    // -------------------------------------------------------------------------
    @Test
    fun engineScrollsToFindMissingElementAndSupportsStaleGuardedOcrFallback() = runBlocking {
        // Part A: Scroll-to-find reveals target on second screen
        val scrollBackend = FakeUiAutomationBackend(
            initialSnapshot = makeSnapshot(
                pkg = "com.android.settings",
                texts = listOf("Network", "Display"),
                clickables = listOf("Network", "Display"),
                scrollables = listOf("RecyclerView")
            )
        )
        scrollBackend.onScrollHook = {
            scrollBackend.currentSnapshot = makeSnapshot(
                pkg = "com.android.settings",
                texts = listOf("About phone", "Bluetooth"),
                clickables = listOf("About phone", "Bluetooth")
            )
            AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Scrolled")
        }
        val scrollEngine = newEngine(scrollBackend)
        val foundAfterScroll = scrollEngine.executeStep(
            AutomationActionSpec(
                actionType = AutomationActionType.TAP_ELEMENT,
                targetDescription = "Bluetooth",
                queryOrText = "Bluetooth",
                retryPolicy = AutomationRetryPolicy.SAFE_LOOKUP
            )
        )
        assertTrue(foundAfterScroll.success)
        assertTrue(scrollBackend.actionsLog.any { it.startsWith("scroll:down") })

        // Part B: OCR fallback executes when screen stays stable, but REJECTS tap if screen mutated mid-OCR
        val stableSnap = makeSnapshot(pkg = "com.custom.canvasapp", texts = listOf("Canvas"), clickables = emptyList())
        val mutatedSnap = makeSnapshot(pkg = "com.custom.canvasapp", texts = listOf("Different Popup"), clickables = listOf("Cancel"))
        val ocrBackend = FakeUiAutomationBackend(initialSnapshot = stableSnap)
        ocrBackend.onVisualOcrHook = { _, _ ->
            // Simulate screen changing while OCR was running!
            ocrBackend.currentSnapshot = mutatedSnap
            VisualTargetMatch(label = "Play", normalizedCenterX = 0.5f, normalizedCenterY = 0.5f, confidence = 0.92f)
        }
        val ocrEngine = newEngine(ocrBackend)
        val staleResult = ocrEngine.executeStep(
            AutomationActionSpec(
                actionType = AutomationActionType.TAP_ELEMENT,
                targetDescription = "Play",
                queryOrText = "Play",
                retryPolicy = AutomationRetryPolicy.NO_RETRY
            )
        )
        assertFalse("Stale coordinate tap must be aborted when screen changes mid-OCR", staleResult.success)
        assertFalse(ocrBackend.actionsLog.any { it.startsWith("tapNorm:") })
    }

    // -------------------------------------------------------------------------
    // 7 & 8. Full Instagram 16-Step Observe-Act-Verify & Loading Settle Wait
    // -------------------------------------------------------------------------
    @Test
    fun instagramWorkflowWaitsForLoadingVerifiesProfileAndVerifiesFollowTransition() = runBlocking {
        val backend = FakeUiAutomationBackend(
            initialSnapshot = makeSnapshot(
                pkg = "com.instagram.android",
                texts = listOf("Instagram", "Home"),
                clickables = listOf("Home", "Search and explore", "Reels", "Profile")
            )
        )

        val searchBoxScreen = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("Search"),
            clickables = listOf("Search"),
            editables = listOf("Search")
        )
        val loadingResultsScreen = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("Loading..."),
            clickables = emptyList()
        )
        val resultsScreen = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahulsharma", "Rahul Sharma"),
            clickables = listOf("rahulsharma · Rahul Sharma", "Other Account")
        )
        val profileBeforeFollow = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahulsharma", "Rahul Sharma", "Posts", "Followers", "Following"),
            clickables = listOf("Follow", "Message")
        )
        val profileAfterFollow = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahulsharma", "Rahul Sharma", "Posts", "Followers", "Following"),
            clickables = listOf("Following", "Message")
        )

        backend.onClickHook = { query, _, _ ->
            when {
                query.contains("Search", ignoreCase = true) -> {
                    backend.currentSnapshot = searchBoxScreen
                    AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Opened search", "Search")
                }
                query.contains("rahulsharma", ignoreCase = true) -> {
                    backend.currentSnapshot = profileBeforeFollow
                    AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Opened profile", query)
                }
                query.equals("Follow", ignoreCase = true) -> {
                    backend.currentSnapshot = profileAfterFollow
                    AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Tapped Follow", "Follow")
                }
                else -> AccessibilityActionResult(false, ToolExecutionStatus.NOT_FOUND, "Missing $query")
            }
        }
        backend.onInputHook = { _, _, _ ->
            // Queue a loading state followed by actual results to test waitForScreenToSettle
            backend.queuedSnapshots.addLast(loadingResultsScreen)
            backend.queuedSnapshots.addLast(resultsScreen)
            AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Typed search")
        }

        val engine = newEngine(backend)
        val plan = AutomationPlan.InstagramWorkflow(
            rawCommand = "Instagram kholo, rahulsharma ko search karo aur follow karo",
            openAppFirst = true,
            searchQuery = "rahulsharma",
            followAction = FollowDirective.FOLLOW
        )
        val result = engine.executePlan(plan, languageCode = "hinglish")

        assertTrue("Follow workflow must succeed", result.success)
        assertTrue("Follow state transition must be verified", result.verified)
        assertTrue(result.message.contains("follow", ignoreCase = true))
        assertNotEquals(
            ScreenUnderstandingEngine.computeFingerprint(profileBeforeFollow),
            ScreenUnderstandingEngine.computeFingerprint(profileAfterFollow)
        )
    }

    // -------------------------------------------------------------------------
    // 9. Failure Recovery & Benign Dialog Dismissal (Never Auto-Taps Permission Allow)
    // -------------------------------------------------------------------------
    @Test
    fun screenUnderstandingDismissesBenignPopupsButNeverAutoClicksSystemPermissions() = runBlocking {
        // Benign popup: "Not now" -> dismissed safely
        val benignSnap = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("Turn on notifications?", "Not now", "Turn on"),
            clickables = listOf("Not now", "Turn on")
        )
        val benignAnalysis = ScreenUnderstandingEngine.analyze(benignSnap)
        val benignDialog = benignAnalysis.detectedDialog
        assertNotNull(benignDialog)
        assertFalse(benignDialog!!.isSystemPermissionOrSecurity)
        assertEquals("Not now", benignDialog.safeDismissLabel)

        val backend = FakeUiAutomationBackend(initialSnapshot = benignSnap)
        val engine = newEngine(backend)
        val dismissRes = engine.executeStep(
            AutomationActionSpec(
                actionType = AutomationActionType.DISMISS_SAFE_DIALOG,
                targetDescription = "Dismiss popup"
            )
        )
        assertTrue(dismissRes.success)
        assertTrue(backend.actionsLog.any { it.startsWith("click:Not now") })

        // System permission dialog: MUST be rejected, never auto-tapped
        val permSnap = makeSnapshot(
            pkg = "com.google.android.permissioncontroller",
            texts = listOf("Allow Instagram to access your contacts?", "Allow", "Don't allow"),
            clickables = listOf("Allow", "Don't allow")
        )
        val permAnalysis = ScreenUnderstandingEngine.analyze(permSnap)
        val permDialog = permAnalysis.detectedDialog
        assertNotNull(permDialog)
        assertTrue(permDialog!!.isSystemPermissionOrSecurity)
        assertEquals(null, permDialog.safeDismissLabel)
    }

    // -------------------------------------------------------------------------
    // 10. Permission Handling (Accessibility Disabled)
    // -------------------------------------------------------------------------
    @Test
    fun missingAccessibilityServiceReturnsPermissionRequiredInSyncedLanguage() = runBlocking {
        val backend = FakeUiAutomationBackend(accessibilityConnected = false)
        val engine = newEngine(backend)

        val resHi = engine.executePlan(
            AutomationPlan.InstagramWorkflow(
                rawCommand = "Is profile ko follow karo",
                followAction = FollowDirective.FOLLOW
            ),
            languageCode = "hi-IN"
        )
        assertFalse(resHi.success)
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, resHi.status)
        assertTrue(resHi.isPermissionBlocked)
        assertTrue(resHi.message.contains("एक्सेसिबिलिटी"))

        val resHinglish = engine.executePlan(
            AutomationPlan.InstagramWorkflow(
                rawCommand = "Is profile ko follow karo",
                followAction = FollowDirective.FOLLOW
            ),
            languageCode = "hinglish"
        )
        assertEquals(ToolExecutionStatus.PERMISSION_REQUIRED, resHinglish.status)
        assertTrue(resHinglish.message.contains("Accessibility"))
    }

    // -------------------------------------------------------------------------
    // 11. Already-Liked Protection (Never Toggles Like Off)
    // -------------------------------------------------------------------------
    @Test
    fun youTubeAlreadyLikedVideoIsNotUnliked() = runBlocking {
        val alreadyLikedSnap = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("CID Episode 1500", "Subscribed", "Share"),
            clickables = listOf("Pause video", "Unlike this video", "Subscribed"),
            elements = listOf(
                ScreenUiElementSummary(
                    text = "",
                    contentDescription = "Unlike this video",
                    viewId = "like_button",
                    className = "android.widget.ToggleButton",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    bounds = "0,500,120,600",
                    isSelected = true
                ),
                ScreenUiElementSummary(
                    text = "Pause video",
                    contentDescription = "Pause video",
                    viewId = "player_pause",
                    className = "android.widget.ImageView",
                    isClickable = true,
                    isEditable = false,
                    isScrollable = false,
                    bounds = "200,200,300,300"
                )
            )
        )
        assertEquals(BinaryUiState.ACTIVE, ScreenUnderstandingEngine.inspectLikeState(alreadyLikedSnap))

        val backend = FakeUiAutomationBackend(initialSnapshot = alreadyLikedSnap)
        val engine = newEngine(backend)
        val result = engine.executePlan(
            AutomationPlan.YouTubeWorkflow(
                rawCommand = "Is video ko like karo",
                likeVideo = true
            ),
            languageCode = "hinglish"
        )
        assertTrue(result.success)
        assertTrue(result.verified)
        assertTrue(result.message.contains("pehle se", ignoreCase = true))
        assertEquals("Must NOT tap Like when already liked", 0, backend.actionsLog.count { it.startsWith("click:") })
    }

    // -------------------------------------------------------------------------
    // 12. Already-Following Protection (Never Unfollows)
    // -------------------------------------------------------------------------
    @Test
    fun instagramAlreadyFollowingProfileIsNotToggledOff() = runBlocking {
        val alreadyFollowingSnap = makeSnapshot(
            pkg = "com.instagram.android",
            texts = listOf("rahulsharma", "Posts", "Followers", "Following"),
            clickables = listOf("Following", "Message")
        )
        assertEquals(BinaryUiState.ACTIVE, ScreenUnderstandingEngine.inspectFollowState(alreadyFollowingSnap))

        val backend = FakeUiAutomationBackend(initialSnapshot = alreadyFollowingSnap)
        val engine = newEngine(backend)
        val result = engine.executePlan(
            AutomationPlan.InstagramWorkflow(
                rawCommand = "Is profile ko follow karo",
                followAction = FollowDirective.FOLLOW
            ),
            languageCode = "hinglish"
        )
        assertTrue(result.success)
        assertTrue(result.verified)
        assertTrue(result.message.contains("pehle se", ignoreCase = true))
        assertEquals("Must NOT tap Following button", 0, backend.actionsLog.count { it.startsWith("click:") })
    }

    // -------------------------------------------------------------------------
    // 13. Already-Subscribed Protection + Subscribe with Optional Notification Popup
    // -------------------------------------------------------------------------
    @Test
    fun youTubeSubscribeVerifiesTransitionDismissesOptionalPopupAndNeverUnsubscribes() = runBlocking {
        // Case A: Already subscribed -> zero clicks
        val subscribedSnap = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("SET India", "Subscribed", "Share"),
            clickables = listOf("Subscribed", "Like", "Pause video")
        )
        assertEquals(BinaryUiState.ACTIVE, ScreenUnderstandingEngine.inspectSubscribeState(subscribedSnap))

        val alreadyBackend = FakeUiAutomationBackend(initialSnapshot = subscribedSnap)
        val alreadyRes = newEngine(alreadyBackend).executePlan(
            AutomationPlan.YouTubeWorkflow(rawCommand = "Is channel ko subscribe karo", subscribeChannel = true),
            languageCode = "en-US"
        )
        assertTrue(alreadyRes.success)
        assertTrue(alreadyRes.message.contains("already subscribed", ignoreCase = true))
        assertEquals(0, alreadyBackend.actionsLog.count { it.startsWith("click:") })

        // Case B: Unsubscribed -> taps Subscribe -> benign popup appears -> safely dismissed -> verified Subscribed
        val beforeSubSnap = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("SET India", "Subscribe", "Share"),
            clickables = listOf("Subscribe", "Like", "Pause video")
        )
        val popupAfterSub = makeSnapshot(
            pkg = "com.google.android.youtube",
            texts = listOf("Notifications", "All", "Personalized", "Not now"),
            clickables = listOf("All", "Personalized", "Not now")
        )
        val subBackend = FakeUiAutomationBackend(initialSnapshot = beforeSubSnap)
        subBackend.onClickHook = { query, _, _ ->
            when {
                query.equals("Subscribe", ignoreCase = true) -> {
                    subBackend.currentSnapshot = popupAfterSub
                    AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Tapped Subscribe", "Subscribe")
                }
                query.equals("Not now", ignoreCase = true) -> {
                    subBackend.currentSnapshot = subscribedSnap
                    AccessibilityActionResult(true, ToolExecutionStatus.EXECUTED, "Dismissed popup", "Not now")
                }
                else -> AccessibilityActionResult(false, ToolExecutionStatus.NOT_FOUND, "Missing $query")
            }
        }
        val subRes = newEngine(subBackend).executePlan(
            AutomationPlan.YouTubeWorkflow(rawCommand = "Subscribe to this channel", subscribeChannel = true),
            languageCode = "en-US"
        )
        assertTrue(subRes.success)
        assertTrue(subRes.verified)
        assertTrue(subBackend.actionsLog.any { it.startsWith("click:Not now") })
    }

    // -------------------------------------------------------------------------
    // 14. Destructive Action Safeguards & Official Uninstall Flow
    // -------------------------------------------------------------------------
    @Test
    fun destructiveActionsEnforceConfirmationForIrreversibleDeletesAndUseOfficialUninstallFlow() = runBlocking {
        val backend = FakeUiAutomationBackend(
            initialSnapshot = makeSnapshot(pkg = "com.example.files", texts = listOf("Settings"), clickables = listOf("Delete Account"))
        )
        val engine = newEngine(backend)

        // Irreversible / bulk deletion without confirmation -> hard-blocked
        val blocked = engine.executePlan(
            AutomationPlan.DestructiveWorkflow(
                rawCommand = "Delete my account permanently",
                targetKind = DestructiveTargetKind.ACCOUNT_OR_BULK_DATA,
                targetName = "account",
                isIrreversibleHighImpact = true,
                explicitUserConfirmed = false
            ),
            languageCode = "en-US"
        )
        assertFalse(blocked.success)
        assertTrue(blocked.requiresConfirmation)
        assertEquals(ToolExecutionStatus.CONFIRMATION_REQUIRED, blocked.status)
        assertTrue(backend.actionsLog.isEmpty())

        // Official Android app uninstall flow -> uses ACTION_DELETE intent, never silently wipes
        val uninstall = engine.executePlan(
            AutomationPlan.DestructiveWorkflow(
                rawCommand = "Uninstall Telegram",
                targetKind = DestructiveTargetKind.APP_UNINSTALL,
                targetName = "Telegram",
                isIrreversibleHighImpact = false
            ),
            languageCode = "en-US"
        )
        assertTrue(uninstall.success)
        assertEquals(AutomationExecutionMethod.INTENT_LAUNCH, uninstall.executedMethod)
        assertTrue(backend.actionsLog.any { it == "uninstall:Telegram" })
    }

    // -------------------------------------------------------------------------
    // 15. Protected Banking / Authentication Screen Privacy Block
    // -------------------------------------------------------------------------
    @Test
    fun protectedBankingScreenBlocksAutomationSafely() = runBlocking {
        val bankingSnap = makeSnapshot(
            pkg = "com.phonepe.app",
            texts = listOf("Enter UPI PIN", "Pay ₹5,000"),
            clickables = listOf("Confirm Payment"),
            isSensitive = true
        )
        val analysis = ScreenUnderstandingEngine.analyze(bankingSnap)
        assertEquals(ObservedScreenKind.PROTECTED_SENSITIVE, analysis.screenKind)
        assertTrue(analysis.isSensitiveProtected)

        val backend = FakeUiAutomationBackend(initialSnapshot = bankingSnap)
        val engine = newEngine(backend)
        val res = engine.executeStep(
            AutomationActionSpec(
                actionType = AutomationActionType.TAP_ELEMENT,
                targetDescription = "Confirm Payment",
                queryOrText = "Confirm Payment",
                verificationCondition = VerificationCondition.ScreenFingerprintChanged
            )
        )
        assertFalse("Protected banking screens must NEVER be automated", res.success)
        assertEquals(ToolExecutionStatus.UNSUPPORTED, res.status)
        assertTrue(backend.actionsLog.isEmpty())
    }
}
