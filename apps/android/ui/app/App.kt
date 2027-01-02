package moe.dov.telesim.phonecontrol

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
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
    BackHandler(navigator.stack.size == 1 && navigator.tab != Tab.STATUS) {
        navigator.show(Tab.STATUS)
    }
    SharedTransitionLayout {
        CompositionLocalProvider(LocalNavigator provides navigator, LocalShared provides this) {
            NavDisplay(
                navigator.stack,
                onBack = navigator::back,
                transitionSpec = { Motion.deeper() },
                popTransitionSpec = { Motion.back() },
                predictivePopTransitionSpec = { Motion.peek() },
                entryProvider =
                    entryProvider {
                        entry<Route.Home> { Home(navigator) }
                        entry<Route.Bind> { BindPage(it) }
                        entry<Route.Settings> { SettingsGroupPage(it.group) }
                        entry<Route.Diagnostics> { DiagnosticsPage() }
                        entry<Route.Tools> { ToolsPage() }
                        entry<Route.Thread> { ThreadPage(it) }
                        entry<Route.Mms> { MmsPage(it.id) }
                        entry<Route.Contacts> { ContactsPage(it.pick) }
                    },
            )
        }
    }
}

@Composable
private fun Home(navigator: Navigator) {
    val pages = rememberSaveableStateHolder()
    Floor(floating = { TabBar(navigator) }) {
        CompositionLocalProvider(LocalBottomSpace provides TabBarHeight + 12.dp) {
            AnimatedContent(
                navigator.tab,
                transitionSpec = { Motion.sideways(targetState > initialState) },
            ) { tab ->
                pages.SaveableStateProvider(tab) { Tabs.getValue(tab).page() }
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

private val LocalShared = compositionLocalOf<SharedTransitionScope> { error("No shared scope") }

/** An avatar that flies from a list to the top of the page it opens. */
@Composable
internal fun Modifier.shared(key: String): Modifier {
    val page: AnimatedVisibilityScope = LocalNavAnimatedContentScope.current
    return with(LocalShared.current) {
        sharedElement(
            rememberSharedContentState(key),
            page,
            boundsTransform = { _, _ -> Motion.move() },
        )
    }
}
