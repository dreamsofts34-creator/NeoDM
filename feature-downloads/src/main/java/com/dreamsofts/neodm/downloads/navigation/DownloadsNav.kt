package com.dreamsofts.neodm.downloads.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

/**
 * The app's route set (Phase 3, T004, research Decision 3.0-1).
 *
 * One sealed set — no string literals at call sites. Routes are the
 * contract between MainActivity's NavHost and every screen: a new
 * destination adds one object here and one `composable()` in the
 * NavHost, never a bare string. Typed arguments use `navArgument`
 * (Navigation 2.10.2); the detail route carries the download id as a
 * Long, so a malformed id can never reach the screen.
 *
 * Bottom tabs are Browser / Downloads / Settings (design-tokens.md:
 * 3-item nav, Downloads the raised middle button). Everything else
 * is a pushed destination, reached from the list or the add sheet.
 * Debug routes (`download` / `health` / `selfheal`) are deliberately
 * NOT here — they live only in MainActivity's debug-only NavHost
 * (T005) and never ship in the release nav.
 */
sealed class NeoDMDestination(val route: String) {
    /** The Downloads tab — the list (3.2). */
    data object Downloads : NeoDMDestination("downloads")

    /** The add sheet (3.1) — opened from the FAB or a share intent. */
    data object Add : NeoDMDestination("downloads/add")

    /** One download's detail (3.2). */
    data object Detail : NeoDMDestination("downloads/{id}") {
        const val ARG_ID = "id"
        fun createRoute(id: Long): String = "downloads/$id"
    }

    /** Queue management (3.4). */
    data object Queues : NeoDMDestination("downloads/queues")

    /** Category management (3.2, T023). */
    data object Categories : NeoDMDestination("downloads/categories")

    /** The scheduler window editor (3.5). */
    data object Scheduler : NeoDMDestination("downloads/scheduler")

    /** Settings (3.6 + 3.13). */
    data object Settings : NeoDMDestination("settings")

    /** "Connect to Muse" (Phase 7.5, T065) — pairing link/key/QR + connected state. */
    data object MuseConnect : NeoDMDestination("settings/muse-connect")

    /** The audit log (Phase 7.8, T074) — every AI action, newest first. */
    data object AuditLog : NeoDMDestination("settings/audit-log")

    /** Self-heal diagnostics (UI v2, 2026-11-30) — heal-log + module health. */
    data object Diagnostics : NeoDMDestination("settings/diagnostics")

    /** Finished-download history (3.10). */
    data object History : NeoDMDestination("downloads/history")

    /** Storage use (3.10). */
    data object Storage : NeoDMDestination("downloads/storage")

    /** First-run onboarding (3.9, at most 4 steps). */
    data object Onboarding : NeoDMDestination("onboarding")

    /** Help (3.13). */
    data object Help : NeoDMDestination("downloads/help")

    /** The browser tab (Phase 4) — the browser process host. */
    data object Browser : NeoDMDestination("browser")

    /**
     * The extractor quality picker (Phase 5.3, T117) — opened from
     * the media flow with the page/manifest URL. The URL is
     * percent-encoded into the route (it carries `?`/`&` of its own);
     * Navigation decodes it back on read.
     */
    data object Extractor : NeoDMDestination("extractor?url={url}") {
        const val ARG_URL = "url"
        fun createRoute(url: String): String = "extractor?url=${Uri.encode(url)}"
    }

    companion object {
        /** The three bottom-tab destinations, in display order. */
        val bottomTabs: List<NeoDMDestination> = listOf(Browser, Downloads, Settings)

        /** True when [route] is a bottom-tab destination (no back stack push). */
        fun isBottomTab(route: String?): Boolean =
            bottomTabs.any { it.route == route }
    }
}

/**
 * Bottom-tab navigation (research Decision 3.0-1): `launchSingleTop`
 * (no duplicate tab on the stack) + `popUpTo` the start destination
 * (a tab tap never deepens the stack) + `restoreState` (a tab keeps
 * its scroll position). The start destination is Downloads — the tab
 * the app opens on.
 */
fun NavController.navigateToBottomTab(destination: NeoDMDestination) {
    navigate(destination.route) {
        launchSingleTop = true
        popUpTo(NeoDMDestination.Downloads.route) { saveState = true }
        restoreState = true
    }
}

/**
 * The `downloads/{id}` argument, typed as Long. Registering the
 * detail destination goes through this so the argument can never be
 * declared twice with different types.
 */
fun NavGraphBuilder.downloadDetailDestination(
    content: @Composable (id: Long) -> Unit,
) {
    composable(
        route = NeoDMDestination.Detail.route,
        arguments = listOf(
            navArgument(NeoDMDestination.Detail.ARG_ID) { type = NavType.LongType },
        ),
    ) { backStackEntry ->
        val id = backStackEntry.arguments?.getLong(NeoDMDestination.Detail.ARG_ID)
            ?: error("Detail route reached without an id")
        content(id)
    }
}
