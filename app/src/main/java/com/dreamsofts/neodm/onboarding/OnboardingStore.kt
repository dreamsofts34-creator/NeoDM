package com.dreamsofts.neodm.onboarding

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * First-run store (Phase 3.9, FR-3.9-01, T066): a dedicated `:app`
 * DataStore (`onboarding` preferences) — deliberately NOT an
 * [com.dreamsofts.neodm.data.EngineSettings] key, so the first-run
 * gate never depends on the settings layer and a settings reset can
 * never re-show onboarding. Owned by [com.dreamsofts.neodm.NeoDMApplication]
 * as a lazy singleton; the gate in `MainActivity` reads it.
 */
class OnboardingStore(
    private val dataStore: DataStore<Preferences>,
) {
    /** Production constructor: the `onboarding` preferences file. */
    constructor(context: Context) : this(
        PreferenceDataStoreFactory.create(
            produceFile = { context.preferencesDataStoreFile("onboarding") },
        ),
    )

    /** False on a fresh install; true once the flow finished or was skipped. */
    val onboardingCompleted: Flow<Boolean> =
        dataStore.data.map { it[COMPLETED_KEY] ?: false }

    suspend fun setOnboardingCompleted() {
        dataStore.edit { it[COMPLETED_KEY] = true }
    }

    companion object {
        private val COMPLETED_KEY = booleanPreferencesKey("onboarding_completed")
    }
}
