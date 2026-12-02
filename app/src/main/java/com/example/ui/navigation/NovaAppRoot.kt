package com.example.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.core.firebase.authStateFlow
import com.example.core.firebase.signOutUser
import com.example.core.preferences.LocalNovaPreferencesStore
import com.example.core.preferences.LocalStudioSettings
import com.example.core.preferences.OnboardingPreferencesStore
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.example.services.admin.AdminRepository
import com.example.services.ai.DeviceControlToolExecutor
import com.example.services.ai.HttpsDirectGeminiApiClient
import com.example.services.ai.NovaAiOrchestrator
import com.example.services.ai.UserApiKeySecureVault
import com.example.services.ai.UserGeminiKeyRepository
import com.example.services.ai.UserKeyGeminiService
import com.example.services.automation.ActionContextTracker
import com.example.services.automation.AndroidUiAutomationBackend
import com.example.services.automation.GenericAppAutomationEngine
import com.example.services.device.DeviceActionExecutor
import com.example.services.device.DeviceActionHistory
import com.example.services.device.DeviceActionValidator
import com.example.services.device.DeviceCapabilityManager
import com.example.services.device.DeviceControlRepository
import com.example.services.device.PermissionManager
import com.example.services.device.VoiceCommandParser
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.services.rtdb.NovaAccessGateResult
import com.example.services.rtdb.NovaAccountSessionManager
import com.example.services.rtdb.NovaRealtimeDatabaseRepository
import com.example.services.subscription.CloudFunctionPurchaseVerificationGateway
import com.example.services.subscription.PlayBillingService
import com.example.services.subscription.SubscriptionManager
import com.example.services.subscription.SubscriptionRepository
import com.example.services.voice.AssistantReturnCoordinator
import com.example.services.voice.NovaVoiceEngine
import com.example.services.voice.VoiceAssistantForegroundService
import com.example.ui.admin.AdminDashboardScreen
import com.example.ui.admin.AdminViewModel
import com.example.ui.apikeys.GeminiApiKeysScreen
import com.example.ui.apikeys.GeminiApiKeysViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.SplashScreen
import com.example.ui.chat.ChatScreen
import com.example.ui.chat.ChatViewModel
import com.example.ui.components.AmbientAuroraBackground
import com.example.ui.components.NovaBottomBar
import com.example.ui.components.NovaErrorBanner
import com.example.ui.components.NovaLoadingState
import com.example.ui.components.NovaNavigationRail
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.onboarding.OnboardingScreen
import com.example.ui.profile.ProfileScreen
import com.example.ui.profile.ProfileViewModel
import com.example.ui.subscription.SubscriptionScreen
import com.example.ui.subscription.SubscriptionViewModel
import com.example.ui.tools.DeviceControlViewModel
import com.example.ui.tools.ToolsScreen
import com.example.ui.tools.ToolsSectionTab
import com.example.ui.voice.VoiceScreen
import com.example.ui.voice.VoiceViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

@Composable
fun NovaAppRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onboardingStore = remember(context) { OnboardingPreferencesStore(context.applicationContext) }
    val onboardingCompleted by onboardingStore.hasCompletedOnboarding
        .collectAsStateWithLifecycle(initialValue = null)

    val currentUser by Firebase.auth.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = Firebase.auth.currentUser)

    var showSplash by remember { mutableStateOf(true) }
    var pendingRegistrationName by remember { mutableStateOf<String?>(null) }

    when {
        showSplash -> {
            SplashScreen(
                onNavigateOnboarding = { showSplash = false },
                onNavigateAuth = { showSplash = false },
                onNavigateMain = { showSplash = false }
            )
        }

        onboardingCompleted == null -> {
            AmbientAuroraBackground {
                NovaLoadingState(
                    message = "Initializing Nova Core…",
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }

        onboardingCompleted == false && currentUser == null -> {
            OnboardingScreen(
                onFinished = {
                    scope.launch { onboardingStore.markOnboardingCompleted() }
                }
            )
        }

        currentUser == null -> {
            AuthScreen(
                onAuthSuccess = { preferredName ->
                    pendingRegistrationName = preferredName
                }
            )
        }

        else -> {
            val user = currentUser!!
            key(user.uid) {
                AuthenticatedNovaShell(
                    firebaseUser = user,
                    pendingDisplayName = pendingRegistrationName,
                    onConsumePendingName = { pendingRegistrationName = null }
                )
            }
        }
    }
}

@Composable
private fun AuthenticatedNovaShell(
    firebaseUser: FirebaseUser,
    pendingDisplayName: String?,
    onConsumePendingName: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val currentUserId = firebaseUser.uid

    val rtdbRepository = remember(context) {
        NovaRealtimeDatabaseRepository(context = context.applicationContext)
    }

    val accountSessionManager = remember(rtdbRepository, currentUserId) {
        NovaAccountSessionManager(repository = rtdbRepository)
    }

    // Bootstrap private users/{uid}, user_preferences/{uid}, and RTDB /nova/users/{uid} on sign-in
    LaunchedEffect(currentUserId, pendingDisplayName) {
        accountSessionManager.startObserving(
            firebaseUser = firebaseUser,
            preferredDisplayName = pendingDisplayName
        )
        val db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
        val userRepo = UserRepository(db)
        userRepo.ensureUserInitialized(
            firebaseUser = firebaseUser,
            preferredDisplayName = pendingDisplayName
        )
        if (pendingDisplayName != null) {
            onConsumePendingName()
        }
    }

    val deviceControlRepository = remember(context, currentUserId) {
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
        val capabilityManager = DeviceCapabilityManager(appCtx)
        val permissionManager = PermissionManager(appCtx)
        DeviceControlRepository(
            capabilityManager = capabilityManager,
            permissionManager = permissionManager,
            parser = VoiceCommandParser(enableGeminiFallback = true),
            validator = DeviceActionValidator(),
            executor = DeviceActionExecutor(appCtx, capabilityManager, permissionManager),
            history = DeviceActionHistory(db)
        )
    }

    val automationEngine = remember(context, deviceControlRepository) {
        GenericAppAutomationEngine(
            backend = AndroidUiAutomationBackend(
                appContext = context.applicationContext,
                deviceControlRepository = deviceControlRepository
            ),
            contextTracker = ActionContextTracker.GLOBAL
        )
    }

    val deviceToolExecutor = remember(context, deviceControlRepository, automationEngine) {
        DeviceControlToolExecutor(
            repository = deviceControlRepository,
            appContext = context.applicationContext,
            automationEngineOverride = automationEngine
        )
    }

    val userKeyRepository = remember(context) {
        val appCtx = context.applicationContext
        val directClient = HttpsDirectGeminiApiClient()
        UserGeminiKeyRepository(
            vault = UserApiKeySecureVault(appCtx),
            apiClient = directClient
        )
    }

    val aiOrchestrator = remember(context, userKeyRepository, deviceToolExecutor) {
        val directClient = HttpsDirectGeminiApiClient()
        NovaAiOrchestrator(
            context = context.applicationContext,
            toolExecutor = deviceToolExecutor,
            userKeyRepository = userKeyRepository,
            userKeyService = UserKeyGeminiService(
                keyRepository = userKeyRepository,
                apiClient = directClient,
                toolExecutor = deviceToolExecutor
            )
        )
    }

    val subscriptionManager = remember(context, currentUserId) {
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
        SubscriptionManager(
            repository = SubscriptionRepository(db),
            userIdProvider = { Firebase.auth.currentUser?.uid },
            unlimitedModeEnabled = SubscriptionManager.DEFAULT_UNLIMITED_MODE_ENABLED
        ).also { it.startObserving(currentUserId) }
    }

    val localStudioStore = remember(context) {
        LocalNovaPreferencesStore(context.applicationContext)
    }

    val verificationGateway = remember {
        CloudFunctionPurchaseVerificationGateway(verifyEndpointUrl = "")
    }

    val voiceEngine = remember(context, currentUserId, userKeyRepository) {
        NovaVoiceEngine(context.applicationContext, userKeyRepository)
    }

    val playBillingService = remember(context, currentUserId) {
        PlayBillingService(
            context = context.applicationContext,
            verificationGateway = verificationGateway
        )
    }

    DisposableEffect(currentUserId) {
        onDispose {
            accountSessionManager.close()
            voiceEngine.release()
            playBillingService.endConnection()
            subscriptionManager.close()
        }
    }

    val rtdbAccessGate by accountSessionManager.accessGate.collectAsStateWithLifecycle()

    val usageSummary by subscriptionManager.usageSummary.collectAsStateWithLifecycle()
    val apiKeysDashboard by userKeyRepository.dashboard.collectAsStateWithLifecycle()
    val studioSettings by localStudioStore.studioSettings
        .collectAsStateWithLifecycle(initialValue = LocalStudioSettings())

    LaunchedEffect(studioSettings.backgroundHandsFreeEnabled) {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (studioSettings.backgroundHandsFreeEnabled && hasMic) {
            VoiceAssistantForegroundService.start(context)
        } else if (!studioSettings.backgroundHandsFreeEnabled) {
            VoiceAssistantForegroundService.stop(context)
        }
    }

    val homeViewModel: HomeViewModel = viewModel(
        key = "home_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                HomeViewModel(UserRepository(db), ChatRepository(db), currentUserId)
            }
        }
    )

    val chatViewModel: ChatViewModel = viewModel(
        key = "chat_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                ChatViewModel(
                    chatRepository = ChatRepository(db),
                    userRepository = UserRepository(db),
                    aiOrchestrator = aiOrchestrator,
                    currentUserId = currentUserId,
                    subscriptionManager = subscriptionManager,
                    voiceEngine = voiceEngine,
                    localStudioStore = localStudioStore,
                    accountSessionManager = accountSessionManager
                )
            }
        }
    )

    val voiceViewModel: VoiceViewModel = viewModel(
        key = "voice_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                VoiceViewModel(
                    userRepository = UserRepository(db),
                    chatRepository = ChatRepository(db),
                    aiOrchestrator = aiOrchestrator,
                    voiceEngine = voiceEngine,
                    deviceControlRepository = deviceControlRepository,
                    currentUserId = currentUserId,
                    subscriptionManager = subscriptionManager,
                    localStudioStore = localStudioStore,
                    automationEngine = automationEngine,
                    accountSessionManager = accountSessionManager
                )
            }
        }
    )

    val deviceControlViewModel: DeviceControlViewModel = viewModel(
        key = "device_control_$currentUserId",
        factory = viewModelFactory {
            initializer {
                DeviceControlViewModel(
                    repository = deviceControlRepository,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val profileViewModel: ProfileViewModel = viewModel(
        key = "profile_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                ProfileViewModel(
                    userRepository = UserRepository(db),
                    chatRepository = ChatRepository(db),
                    voiceEngine = voiceEngine,
                    currentUserId = currentUserId,
                    localStudioStore = localStudioStore,
                    adminRepository = AdminRepository(
                        db = db,
                        keyPoolManager = aiOrchestrator.backendGateway.keyPoolManager,
                        billingBackendConfigured = verificationGateway.isBackendConfigured,
                        rtdbRepository = rtdbRepository
                    )
                )
            }
        }
    )

    val subscriptionViewModel: SubscriptionViewModel = viewModel(
        key = "subscription_$currentUserId",
        factory = viewModelFactory {
            initializer {
                SubscriptionViewModel(
                    subscriptionManager = subscriptionManager,
                    playBillingService = playBillingService,
                    currentUserId = currentUserId
                )
            }
        }
    )

    val adminViewModel: AdminViewModel = viewModel(
        key = "admin_$currentUserId",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val db = FirebaseFirestore.getInstance(app.getString(R.string.firestore_database_id))
                AdminViewModel(
                    adminRepository = AdminRepository(
                        db = db,
                        keyPoolManager = aiOrchestrator.backendGateway.keyPoolManager,
                        billingBackendConfigured = verificationGateway.isBackendConfigured,
                        rtdbRepository = rtdbRepository
                    )
                )
            }
        }
    )

    val geminiApiKeysViewModel: GeminiApiKeysViewModel = viewModel(
        key = "gemini_api_keys_$currentUserId",
        factory = viewModelFactory {
            initializer {
                GeminiApiKeysViewModel(keyRepository = userKeyRepository)
            }
        }
    )

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: NovaRoutes.HOME
    var pendingChatSessionId by remember { mutableStateOf<String?>(null) }
    var pendingToolsTab by remember { mutableStateOf<ToolsSectionTab?>(null) }

    val isFullScreenOverlayRoute = currentRoute == NovaRoutes.SUBSCRIPTIONS ||
        currentRoute == NovaRoutes.ADMIN ||
        currentRoute == NovaRoutes.GEMINI_API_KEYS

    var lastNavTimestampMs by remember { mutableLongStateOf(0L) }
    val latestRoute by rememberUpdatedState(currentRoute)
    val latestOverlayFlag by rememberUpdatedState(isFullScreenOverlayRoute)

    val navigateToRoute: (String) -> Unit = { route ->
        val now = System.currentTimeMillis()
        // Prevent duplicate stacked navigation events, same-tab churn, or rapid-tap overlaps
        if (route != latestRoute && (now - lastNavTimestampMs) >= 140L) {
            lastNavTimestampMs = now
            // Manual tab selection always takes priority over pending background auto-return
            AssistantReturnCoordinator.clearAutoReturnToVoice()
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    val openDetailRoute: (String) -> Unit = { route ->
        val now = System.currentTimeMillis()
        if (route != latestRoute && (now - lastNavTimestampMs) >= 140L) {
            lastNavTimestampMs = now
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
    }

    // Observe explicit assistant deep-links (e.g. Voice notification tap or wake overlay)
    val pendingAssistantRoute by AssistantReturnCoordinator.pendingRoute.collectAsStateWithLifecycle()
    LaunchedEffect(pendingAssistantRoute) {
        val target = AssistantReturnCoordinator.consumePendingRoute() ?: return@LaunchedEffect
        if (target != latestRoute) {
            lastNavTimestampMs = 0L
            navigateToRoute(target)
        }
    }

    // Automatically return to Voice Assistant screen when resuming the app after an active voice
    // session or voice-triggered external switch, while preserving full conversation state.
    val appLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(appLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (AssistantReturnCoordinator.shouldAutoReturnToVoice() &&
                    latestRoute != NovaRoutes.VOICE &&
                    !latestOverlayFlag
                ) {
                    AssistantReturnCoordinator.clearAutoReturnToVoice()
                    lastNavTimestampMs = 0L
                    navigateToRoute(NovaRoutes.VOICE)
                }
            }
        }
        appLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            appLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    AmbientAuroraBackground {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavigationRail = maxWidth >= 700.dp

            Row(modifier = Modifier.fillMaxSize()) {
                if (useNavigationRail && !isFullScreenOverlayRoute) {
                    NovaNavigationRail(
                        currentRoute = currentRoute,
                        onNavigate = { dest -> navigateToRoute(dest.route) }
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    val density = LocalDensity.current
                    val showBottomBar = !useNavigationRail && !isFullScreenOverlayRoute
                    var bottomBarHeightPx by remember { mutableIntStateOf(0) }
                    val measuredBottomBarHeight = if (showBottomBar && bottomBarHeightPx > 0) {
                        with(density) { bottomBarHeightPx.toDp() }
                    } else {
                        0.dp
                    }

                    NavHost(
                        navController = navController,
                        startDestination = NovaRoutes.HOME,
                        enterTransition = { EnterTransition.None },
                        exitTransition = { ExitTransition.None },
                        popEnterTransition = { EnterTransition.None },
                        popExitTransition = { ExitTransition.None },
                        modifier = Modifier.fillMaxSize()
                    ) {
                        composable(NovaRoutes.HOME) {
                            HomeScreen(
                                viewModel = homeViewModel,
                                onOpenChat = { sessionId ->
                                    pendingChatSessionId = sessionId
                                    navigateToRoute(NovaRoutes.CHAT)
                                },
                                onOpenVoice = { navigateToRoute(NovaRoutes.VOICE) },
                                onOpenTools = { navigateToRoute(NovaRoutes.TOOLS) },
                                usageSummary = usageSummary,
                                visualCoreMode = studioSettings.visualCoreMode,
                                brandName = studioSettings.resolvedBrandName,
                                assistantCallsign = studioSettings.resolvedCallsign,
                                onOpenSubscriptions = { openDetailRoute(NovaRoutes.SUBSCRIPTIONS) }
                            )
                        }

                        composable(NovaRoutes.CHAT) {
                            ChatScreen(
                                viewModel = chatViewModel,
                                initialSessionId = pendingChatSessionId,
                                onInitialSessionConsumed = { pendingChatSessionId = null },
                                onOpenSubscriptions = { openDetailRoute(NovaRoutes.SUBSCRIPTIONS) },
                                onOpenVoice = { navigateToRoute(NovaRoutes.VOICE) },
                                bottomBarHeight = measuredBottomBarHeight,
                                hasBottomBar = showBottomBar
                            )
                        }

                        composable(NovaRoutes.VOICE) {
                            VoiceScreen(
                                viewModel = voiceViewModel,
                                visualCoreMode = studioSettings.visualCoreMode,
                                onOpenSubscriptions = { openDetailRoute(NovaRoutes.SUBSCRIPTIONS) },
                                bottomBarHeight = measuredBottomBarHeight,
                                hasBottomBar = showBottomBar
                            )
                        }

                        composable(NovaRoutes.TOOLS) {
                            ToolsScreen(
                                deviceControlViewModel = deviceControlViewModel,
                                keyPoolManager = aiOrchestrator.backendGateway.keyPoolManager,
                                onOpenChat = { navigateToRoute(NovaRoutes.CHAT) },
                                onOpenVoice = { navigateToRoute(NovaRoutes.VOICE) },
                                onOpenProfile = { navigateToRoute(NovaRoutes.PROFILE) },
                                onOpenSubscriptions = { openDetailRoute(NovaRoutes.SUBSCRIPTIONS) },
                                initialTab = pendingToolsTab,
                                onInitialTabConsumed = { pendingToolsTab = null }
                            )
                        }

                        composable(NovaRoutes.PROFILE) {
                            ProfileScreen(
                                viewModel = profileViewModel,
                                onSignOut = {
                                    signOutUser(
                                        credentialManager = credentialManager,
                                        scope = scope
                                    )
                                },
                                usageSummary = usageSummary,
                                apiKeysDashboard = apiKeysDashboard,
                                onOpenSubscriptions = { openDetailRoute(NovaRoutes.SUBSCRIPTIONS) },
                                onOpenAdminDashboard = { openDetailRoute(NovaRoutes.ADMIN) },
                                onOpenPermissionsDashboard = {
                                    pendingToolsTab = ToolsSectionTab.PERMISSIONS
                                    navigateToRoute(NovaRoutes.TOOLS)
                                },
                                onOpenGeminiApiKeys = { openDetailRoute(NovaRoutes.GEMINI_API_KEYS) }
                            )
                        }

                        composable(NovaRoutes.SUBSCRIPTIONS) {
                            SubscriptionScreen(
                                viewModel = subscriptionViewModel,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(NovaRoutes.ADMIN) {
                            AdminDashboardScreen(
                                viewModel = adminViewModel,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(NovaRoutes.GEMINI_API_KEYS) {
                            GeminiApiKeysScreen(
                                viewModel = geminiApiKeysViewModel,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }
                    }

                    val activeRestriction = rtdbAccessGate as? NovaAccessGateResult.Blocked
                    if (activeRestriction != null &&
                        (activeRestriction.isAccountRestriction || activeRestriction.isMaintenance) &&
                        currentRoute != NovaRoutes.ADMIN
                    ) {
                        NovaErrorBanner(
                            message = "${activeRestriction.title}: ${activeRestriction.message}",
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }

                    if (showBottomBar) {
                        NovaBottomBar(
                            currentRoute = currentRoute,
                            onNavigate = { dest -> navigateToRoute(dest.route) },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .onSizeChanged { size ->
                                    if (size.height > 0 && size.height != bottomBarHeightPx) {
                                        bottomBarHeightPx = size.height
                                    }
                                }
                        )
                    }
                }
            }
        }
    }
}
