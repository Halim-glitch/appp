package com.example.core.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.onboardingDataStore by preferencesDataStore(name = "nova_onboarding_prefs")

class OnboardingPreferencesStore(private val context: Context) {
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_completed")

    val hasCompletedOnboarding: Flow<Boolean> = context.onboardingDataStore.data
        .map { prefs -> prefs[keyOnboardingDone] ?: false }

    suspend fun markOnboardingCompleted() {
        context.onboardingDataStore.edit { prefs ->
            prefs[keyOnboardingDone] = true
        }
    }
}
