package com.example.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Person
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R

object NovaRoutes {
    const val HOME = "home"
    const val CHAT = "chat"
    const val VOICE = "voice"
    const val TOOLS = "tools"
    const val PROFILE = "profile"
    const val SUBSCRIPTIONS = "subscriptions"
    const val ADMIN = "admin"
    const val GEMINI_API_KEYS = "gemini_api_keys"
}

enum class NovaDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME(
        route = NovaRoutes.HOME,
        labelRes = R.string.nav_home,
        selectedIcon = Icons.Rounded.AutoAwesome,
        unselectedIcon = Icons.Outlined.AutoAwesome
    ),
    CHAT(
        route = NovaRoutes.CHAT,
        labelRes = R.string.nav_chat,
        selectedIcon = Icons.Rounded.ChatBubble,
        unselectedIcon = Icons.Outlined.ChatBubbleOutline
    ),
    VOICE(
        route = NovaRoutes.VOICE,
        labelRes = R.string.nav_voice,
        selectedIcon = Icons.Rounded.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq
    ),
    TOOLS(
        route = NovaRoutes.TOOLS,
        labelRes = R.string.nav_tools,
        selectedIcon = Icons.Rounded.GridView,
        unselectedIcon = Icons.Outlined.GridView
    ),
    PROFILE(
        route = NovaRoutes.PROFILE,
        labelRes = R.string.nav_profile,
        selectedIcon = Icons.Rounded.Person,
        unselectedIcon = Icons.Outlined.PersonOutline
    );

    companion object {
        val bottomDestinations: List<NovaDestination> = entries
    }
}
