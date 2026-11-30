package com.dreamsofts.neodm.downloads.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt bindings for `:feature-downloads` (Phase 3, T010): the list
 * preferences DataStore (`neodm_list_prefs`, separate from settings so
 * a settings clear never wipes the list layout). One instance per
 * process — the list ViewModel and the add sheet share it.
 */
@Module
@InstallIn(SingletonComponent::class)
object DownloadsModule {

    @Provides
    @Singleton
    fun provideListPreferences(@ApplicationContext context: Context): ListPreferences {
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("neodm_list_prefs") },
            )
        return ListPreferences(dataStore)
    }
}
