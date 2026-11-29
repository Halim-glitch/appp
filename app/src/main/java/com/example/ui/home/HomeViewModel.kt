package com.example.ui.home

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.state.OrbState
import com.example.core.state.UiState
import com.example.data.model.ChatSession
import com.example.data.model.UserPreferences
import com.example.data.model.UserProfile
import com.example.data.repository.ChatRepository
import com.example.data.repository.UserRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class HomeDashboardData(
    val profile: UserProfile?,
    val preferences: UserPreferences,
    val recentSessions: List<ChatSession>,
    val totalSessionCount: Int
)

class HomeViewModel(
    userRepository: UserRepository,
    chatRepository: ChatRepository,
    currentUserId: String
) : ViewModel() {

    private val _orbState = MutableStateFlow(OrbState.IDLE)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    val dashboardState: StateFlow<UiState<HomeDashboardData>> = combine(
        userRepository.observeUserProfile(currentUserId),
        userRepository.observeUserPreferences(currentUserId),
        chatRepository.observeSessions(currentUserId)
    ) { profile, prefs, sessions ->
        UiState.Success(
            HomeDashboardData(
                profile = profile,
                preferences = prefs ?: UserPreferences(userId = currentUserId),
                recentSessions = sessions.take(4),
                totalSessionCount = sessions.size
            )
        ) as UiState<HomeDashboardData>
    }.catch { error ->
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing home dashboard", rootError)
        emit(UiState.Error(rootError.localizedMessage ?: "Failed to sync Nova dashboard."))
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading
    )

    fun setOrbState(state: OrbState) {
        _orbState.value = state
    }

    fun cycleOrbState() {
        val all = OrbState.entries
        val nextIndex = (all.indexOf(_orbState.value) + 1) % all.size
        _orbState.value = all[nextIndex]
    }

    private companion object {
        const val TAG = "HomeViewModel"
        const val STOP_TIMEOUT_MILLIS = 5000L
    }
}
