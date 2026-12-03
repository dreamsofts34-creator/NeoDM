package com.dreamsofts.neodm.downloads.di

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The Downloads list's branches (Phase 3.2, FR-3.2-01): which rows a
 * branch shows. The ViewModel maps each branch to a Room status set
 * (T020); the branch itself is only a persistence key here.
 */
enum class ListBranch {
    ALL,
    UNFINISHED,
    FINISHED,
    QUEUES,
}

/** The list's sort orders (Phase 3.2, FR-3.2-05). */
enum class ListSort {
    /** File name, A–Z (`COLLATE NOCASE`). */
    NAME,

    /** Largest first. */
    SIZE,

    /** Newest first. */
    DATE,

    /** Status name, then newest first. */
    STATUS,

    /**
     * Spec 025 UX-13: the manual queue order (priority, then
     * oldest first) — the only sort under which move up / down is
     * visible, because the other sorts re-order the list by their
     * own key.
     */
    MANUAL,
}

/** The list's filter tabs (Phase 3.2, FR-3.2-05). */
enum class ListFilter {
    /** Every row in the branch. */
    ALL,

    /** Every non-terminal status, including PAUSED. */
    ACTIVE,

    /** COMPLETED only. */
    DONE,
}

/**
 * List sort/filter persistence (Phase 3.2, T010/T020 decision): the
 * per-branch sort + filter, stored in a small DataStore
 * (`neodm_list_prefs`) — a UI preference, NOT an engine setting
 * (engine settings are download behaviour; list sort is how the user
 * looks at the list). Keys are `sort_<branch>` / `filter_<branch>`;
 * values are the enum names. An unknown stored value (a renamed enum)
 * falls back to the default, never crashes the list.
 */
class ListPreferences(private val dataStore: DataStore<Preferences>) {

    fun sort(branch: ListBranch): Flow<ListSort> =
        dataStore.data.map { preferences ->
            readEnum(preferences[stringPreferencesKey(SORT_KEY_PREFIX + branch.name)], ListSort.DATE)
        }

    suspend fun setSort(branch: ListBranch, sort: ListSort) {
        dataStore.edit { preferences ->
            preferences[stringPreferencesKey(SORT_KEY_PREFIX + branch.name)] = sort.name
        }
    }

    fun filter(branch: ListBranch): Flow<ListFilter> =
        dataStore.data.map { preferences ->
            readEnum(preferences[stringPreferencesKey(FILTER_KEY_PREFIX + branch.name)], ListFilter.ALL)
        }

    suspend fun setFilter(branch: ListBranch, filter: ListFilter) {
        dataStore.edit { preferences ->
            preferences[stringPreferencesKey(FILTER_KEY_PREFIX + branch.name)] = filter.name
        }
    }

    /**
     * Phase 3.3.3 (T032, FR-3.3-07): whether the in-context
     * `POST_NOTIFICATIONS` request has been answered — asked once at
     * the first download, never again after a decision (granted,
     * denied, or "not now"). A UI preference like sort/filter, not
     * an engine setting.
     */
    fun notificationPermissionAsked(): Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[booleanPreferencesKey(NOTIFICATION_PERMISSION_ASKED_KEY)] ?: false
        }

    suspend fun setNotificationPermissionAsked(asked: Boolean) {
        dataStore.edit { preferences ->
            preferences[booleanPreferencesKey(NOTIFICATION_PERMISSION_ASKED_KEY)] = asked
        }
    }

    /**
     * Spec 025 §26 (`hidden`): whether hidden downloads are shown
     * in the list. Default false — hidden rows are excluded unless
     * the user turns this on (the list screen's "Show hidden" chip).
     * Global, not per branch: a hidden row is hidden everywhere.
     */
    fun showHidden(): Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[booleanPreferencesKey(SHOW_HIDDEN_KEY)] ?: false
        }

    suspend fun setShowHidden(show: Boolean) {
        dataStore.edit { preferences ->
            preferences[booleanPreferencesKey(SHOW_HIDDEN_KEY)] = show
        }
    }

    /**
     * Spec 025 UX-13: whether the branch's sort runs reversed
     * (Z–A, smallest first, oldest first). Stored per branch next
     * to the sort itself; default false = the long-standing order.
     */
    fun sortReversed(branch: ListBranch): Flow<Boolean> =
        dataStore.data.map { preferences ->
            preferences[booleanPreferencesKey(SORT_REVERSED_KEY_PREFIX + branch.name)] ?: false
        }

    suspend fun setSortReversed(branch: ListBranch, reversed: Boolean) {
        dataStore.edit { preferences ->
            preferences[booleanPreferencesKey(SORT_REVERSED_KEY_PREFIX + branch.name)] = reversed
        }
    }

    private inline fun <reified T : Enum<T>> readEnum(raw: String?, default: T): T {
        if (raw == null) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    companion object {
        private const val SORT_KEY_PREFIX = "sort_"
        private const val SORT_REVERSED_KEY_PREFIX = "sort_reversed_"
        private const val FILTER_KEY_PREFIX = "filter_"
        private const val SHOW_HIDDEN_KEY = "show_hidden"
        private const val NOTIFICATION_PERMISSION_ASKED_KEY = "notification_permission_asked"
    }
}
