package moe.dov.telesim.phonecontrol

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlin.math.sign
import moe.dov.telesim.R

private class TabLook(
    val label: String,
    @DrawableRes val icon: Int,
    @DrawableRes val lit: Int,
    val page: @Composable () -> Unit,
)

private val Tabs =
    mapOf(
        Tab.STATUS to
            TabLook("状态", R.drawable.ic_cable, R.drawable.ic_cable_filled) { StatusPage() },
        Tab.CALLS to TabLook("通话", R.drawable.ic_call, R.drawable.ic_call_filled) { CallsPage() },
        Tab.MESSAGES to
            TabLook("短信", R.drawable.ic_chat_bubble, R.drawable.ic_chat_bubble_filled) {
                MessagesPage()
            },
        Tab.SETTINGS to
            TabLook("设置", R.drawable.ic_settings, R.drawable.ic_settings_filled) {
                SettingsPage()
            },
    )

private val TabBarHeight = 64.dp

/** Fills the window of an activity with a screen of the app. */
internal fun ComponentActivity.show(
    overlays: Overlays,
    dark: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val bars =
        if (dark == true) SystemBarStyle.dark(Color.TRANSPARENT)
        else SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(bars, bars)
    window.isNavigationBarContrastEnforced = false
    setContent {
        TeleSIMTheme(dark ?: isSystemInDarkTheme()) { OverlayHost(overlays, content) }
    }
}

@Composable
internal fun App(navigator: Navigator) {
    // Here and not in Home: a quick second press comes before Home is back on screen.
    BackHandler(navigator.depth == 1 && navigator.tab != Tab.STATUS) {
        navigator.show(Tab.STATUS)
    }
    Box {
        CompositionLocalProvider(LocalNavigator provides navigator) {
            Pages(navigator) { route ->
                when (route) {
                    Route.Home -> Home(navigator)
                    is Route.Bind -> BindPage(route)
                    is Route.Settings -> SettingsGroupPage(route.group)
                    Route.Diagnostics -> DiagnosticsPage()
                    Route.Tools -> ToolsPage()
                    is Route.Thread -> ThreadPage(route)
                    is Route.Mms -> MmsPage(route.id)
                    is Route.Contacts -> ContactsPage(route.pick)
                }
            }
        }
    }
}

@Composable
private fun Home(navigator: Navigator) {
    // Holds what a tab had saved until it is looked at again after a restart.
    val saved = rememberSaveableStateHolder()
    val seen = remember { mutableSetOf<Tab>() }
    seen += navigator.tab
    val switch = updateTransition(navigator.tab)
    Floor(floating = { TabBar(navigator) }) {
        CompositionLocalProvider(LocalBottomSpace provides TabBarHeight + 12.dp) {
            for (tab in Tab.entries) if (tab in seen)
                key(tab) {
                    val alpha by
                        switch.animateFloat({
                            if (targetState == tab) tween(200, delayMillis = 60)
                            else Motion.leave(90)
                        }) {
                            if (it == tab) 1f else 0f
                        }
                    // A tab waits on the side it has in the bar.
                    val side by
                        switch.animateFloat({
                            if (targetState == tab) Motion.arrive(320) else snap(delayMillis = 90)
                        }) {
                            tab.compareTo(it).sign.toFloat()
                        }
                    val chosen = tab == navigator.tab
                    val hidden by remember(chosen) { derivedStateOf { !chosen && alpha == 0f } }
                    Kept(
                        shown = { !hidden },
                        top = chosen,
                        front = chosen,
                        alpha = { alpha },
                        move = { translate(left = side * size.width / 14) },
                    ) {
                        saved.SaveableStateProvider(tab) { Tabs.getValue(tab).page() }
                    }
                }
        }
    }
}

@Composable
private fun BoxScope.TabBar(navigator: Navigator) {
    GlassTabs(
        Tabs.size,
        navigator.tab.ordinal,
        { navigator.show(Tab.entries[it]) },
        Modifier.align(Alignment.BottomCenter)
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomEdge() + 12.dp)
            .widthIn(max = 440.dp),
        TabBarHeight,
    ) { index, lit ->
        val look = Tabs.getValue(Tab.entries[index])
        Icon(painterResource(if (lit) look.lit else look.icon), null, Modifier.size(24.dp))
        Text(look.label, style = MaterialTheme.typography.labelSmall)
    }
}
