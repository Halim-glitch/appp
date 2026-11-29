package com.example

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.core.firebase.configureAppCheck
import com.example.ui.navigation.NovaAppRoot
import com.example.ui.theme.NovaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before UI, ViewModels, or Firebase operations
        configureAppCheck(this, intent)
        applyWakeOverlayIfRequested(intent)
        dispatchAssistantRouteFromIntent(intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            NovaTheme {
                NovaAppRoot()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyWakeOverlayIfRequested(intent)
        dispatchAssistantRouteFromIntent(intent)
    }

    private fun dispatchAssistantRouteFromIntent(launchIntent: Intent?) {
        val explicitRoute = launchIntent?.getStringExtra(EXTRA_OPEN_ROUTE)?.trim().orEmpty()
        val isWakeOverlay = launchIntent?.getBooleanExtra(EXTRA_WAKE_ASSISTANT_OVERLAY, false) == true
        when {
            explicitRoute.isNotEmpty() -> {
                com.example.services.voice.AssistantReturnCoordinator.requestRoute(explicitRoute)
            }
            isWakeOverlay -> {
                com.example.services.voice.AssistantReturnCoordinator.requestRoute(
                    com.example.ui.navigation.NovaRoutes.VOICE
                )
            }
        }
    }

    private fun applyWakeOverlayIfRequested(launchIntent: Intent?) {
        val shouldWake = launchIntent?.getBooleanExtra(EXTRA_WAKE_ASSISTANT_OVERLAY, false) == true
        if (!shouldWake) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        }
    }

    companion object {
        const val EXTRA_WAKE_ASSISTANT_OVERLAY = "com.example.extra.WAKE_ASSISTANT_OVERLAY"
        const val EXTRA_OPEN_ROUTE = "com.example.extra.OPEN_ROUTE"
    }
}
