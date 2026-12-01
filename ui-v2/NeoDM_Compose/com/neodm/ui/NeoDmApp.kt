package com.neodm.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neodm.ui.components.*
import com.neodm.ui.model.NavTab
import com.neodm.ui.model.NeoState
import com.neodm.ui.model.SubPage
import com.neodm.ui.model.isWebLink
import com.neodm.ui.screens.*
import com.neodm.ui.theme.Neo
import com.neodm.ui.theme.NeoTheme
import kotlinx.coroutines.delay

/**
 * Poori UI ka entry point.
 *
 * @param state        UI state (apni app ka data yahan se connect karein)
 * @param onItemClick  jin buttons ka abhi koi action nahi, un mein se kaafi ka naam yahan aata hai
 * @param pageContent  web page ka area; yahan apna WebView dein
 */
@Composable
fun NeoDmApp(
    state: NeoState = remember { NeoState() },
    onItemClick: (String) -> Unit = {},
    pageContent: @Composable (url: String) -> Unit = { SamplePage() },
) {
    if (state.isDemo) {
        LaunchedEffect(state) {
            while (true) {
                delay(1500)
                state.demoTick()
            }
        }
    }
    LaunchedEffect(state.toastKey) {
        if (state.toastMessage != null) {
            delay(1800)
            state.clearToast()
        }
    }

    // Tab badalne par har screen ki scroll position yaad rakhta hai
    val screens = rememberSaveableStateHolder()
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    LaunchedEffect(state.sheetOpen) {
        if (!state.sheetOpen) focus.clearFocus() // keyboard band
    }

    NeoTheme(state.themeMode) {
        val c = Neo.colors
        SystemBarIcons(darkBackground = c.isDark)
        BackHandler(
            enabled = state.sheetOpen || state.menuOpen || state.tabsOpen ||
                state.subPage != null || state.pageUrl != null || state.navTab != NavTab.Downloads,
        ) {
            when {
                state.sheetOpen -> state.sheetOpen = false
                state.menuOpen -> state.menuOpen = false
                state.tabsOpen -> state.tabsOpen = false
                state.subPage != null -> state.subPage = null
                state.pageUrl != null -> state.pageUrl = null
                else -> state.go(NavTab.Downloads)
            }
        }

        Box(Modifier.fillMaxSize().background(c.bg)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    screens.SaveableStateProvider(state.navTab) {
                        when (state.navTab) {
                            NavTab.Browser -> BrowserScreen(state)
                            NavTab.Downloads -> DownloadsScreen(state, Modifier.statusBarsPadding())
                            NavTab.Settings -> SettingsScreen(state, Modifier.statusBarsPadding(), onItemClick)
                        }
                    }
                    PageOverlay(state, pageContent)
                }
                BottomBar(state.navTab, state::go)
            }

            when (state.subPage) {
                SubPage.Dual -> DualScreen(state, onBack = { state.subPage = null }, onItemClick = onItemClick)
                SubPage.Ai -> AiScreen(state, onBack = { state.subPage = null })
                null -> Unit
            }
            if (state.tabsOpen) TabSwitcher(state)
            if (state.menuOpen) BrowserMenu(state, onItemClick)

            AnimatedVisibility(state.sheetOpen, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier.fillMaxSize().background(Color(0xFF15110F).copy(alpha = .5f))
                        .plainClick { state.sheetOpen = false },
                )
            }
            AnimatedVisibility(
                state.sheetOpen,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it },
                exit = slideOutVertically { it },
            ) {
                AddDownloadSheet(
                    url = state.sheetUrl,
                    onUrlChange = { state.sheetUrl = it },
                    isDemo = state.isDemo,
                    dualOn = state.dualEnabled,
                    onPaste = {
                        val text = clipboard.getText()?.text?.trim().orEmpty()
                        if (isWebLink(text)) {
                            state.sheetUrl = text
                            state.toast("Link pasted")
                        } else {
                            state.toast("No link in clipboard")
                        }
                    },
                    onStart = {
                        // Band hote waqt double tap se do downloads na banein
                        if (state.sheetOpen) {
                            if (isWebLink(state.sheetUrl.trim())) state.sheetOpen = false
                            state.startDownload(state.sheetUrl)
                        }
                    },
                )
            }

            state.toastMessage?.let { message ->
                Text(
                    message, color = c.bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 92.dp)
                        .background(c.ink, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                )
            }
        }
    }
}

/** App ke andar theme force karne par bhi status / navigation bar ke icons saaf nazar aayein. */
@Composable
private fun SystemBarIcons(darkBackground: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        var context: Context = view.context
        while (context !is Activity && context is ContextWrapper) context = context.baseContext
        val window = (context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkBackground
            isAppearanceLightNavigationBars = !darkBackground
        }
    }
}

@Composable
private fun BottomBar(selected: NavTab, onSelect: (NavTab) -> Unit) {
    val c = Neo.colors
    // Box clip nahi karta, is liye beech wala button bar se upar nikalta hai
    Column(Modifier.fillMaxWidth().background(c.card).navigationBarsPadding()) {
        Divider1()
        Row(Modifier.fillMaxWidth().height(71.dp), verticalAlignment = Alignment.CenterVertically) {
            NavItem("Browser", NeoIcon.Globe, selected == NavTab.Browser, Modifier.weight(1f)) {
                onSelect(NavTab.Browser)
            }
            CenterNavItem(selected == NavTab.Downloads, Modifier.weight(1f)) { onSelect(NavTab.Downloads) }
            NavItem("Settings", NeoIcon.Sliders, selected == NavTab.Settings, Modifier.weight(1f)) {
                onSelect(NavTab.Settings)
            }
        }
    }
}

@Composable
private fun NavItem(label: String, icon: NeoIcon, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (on) Neo.colors.ink else Neo.colors.mute
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Ico(icon, tint = color)
        Text(label, color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CenterNavItem(on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = Neo.colors
    Column(
        modifier.offset(y = (-12).dp).plainClick(onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.size(56.dp).background(c.bg, RoundedCornerShape(20.dp)).padding(4.dp)
                .background(if (on) c.pri else c.ink, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) { Ico(NeoIcon.Down, tint = if (on) Color.White else c.bg) }
        Text(
            "Downloads", color = if (on) c.ink else c.mute,
            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}
