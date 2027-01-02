package moe.dov.telesim.phonecontrol

import android.os.Bundle
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.toMutableStateList
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface Route {
    /** The four tabs. */
    @Serializable data object Home : Route

    /** @param form shows the form even when the phone is already bound */
    @Serializable
    data class Bind(
        val form: Boolean = false,
        val server: String = "",
        val code: String = "",
        val problem: String = "",
    ) : Route

    @Serializable data class Settings(val group: SettingsGroup) : Route

    @Serializable data object Diagnostics : Route

    @Serializable data object Tools : Route

    /** @param address empty for a new message */
    @Serializable data class Thread(val address: String, val body: String = "") : Route

    @Serializable data class Mms(val id: String) : Route

    /** @param pick hands the number back to the page below instead of offering actions */
    @Serializable data class Contacts(val pick: Boolean = false) : Route
}

internal enum class Tab {
    STATUS,
    CALLS,
    MESSAGES,
    SETTINGS,
}

/** Where the user is. Owned by the activity, because intents and the setup steer it as well. */
@Stable
internal class Navigator(
    saved: Bundle?,
    start: Route = Route.Home,
    /** What back does on the first page. */
    private val leave: () -> Unit = {},
) {
    private val restored = saved?.getBundle(KEY)?.let { decodeFromSavedState<Place>(it) }

    /** From the bottom up, with those that are closed but still on their way out. */
    val pages =
        (restored?.stack ?: mapOf(0 to start))
            .entries
            .runningFold(null as Page?) { below, (id, route) -> Page(id, route, below, shown = 1f) }
            .filterNotNull()
            .toMutableStateList()
    private var next = pages.last().id + 1
    private val open
        get() = pages.filter { !it.leaving }

    val top
        get() = open.last()

    val depth
        get() = open.size

    var tab by mutableStateOf(restored?.tab ?: Tab.STATUS)
        private set

    /** What is typed on the keypad. It outlives the keypad, as a call may interrupt the typing. */
    val number = TextFieldState(restored?.number.orEmpty())
    var keypad by mutableStateOf(restored?.keypad ?: false)

    /** What the list of messages shows. A conversation opens with it and reads its own later. */
    var inbox: Inbox? = null

    /** The contact chosen on the page above. */
    var picked by mutableStateOf<String?>(null)

    /** Whether the setup may ask something without getting in the way. */
    val undisturbed: Boolean
        get() =
            when (top.route) {
                Route.Home -> tab == Tab.STATUS || tab == Tab.SETTINGS
                is Route.Settings,
                Route.Diagnostics,
                Route.Tools -> true
                else -> false
            }

    fun open(route: Route) {
        if (top.route != route) pages += Page(next++, route, top, shown = 0f)
    }

    fun back() {
        if (depth > 1) top.leaving = true else leave()
    }

    fun show(next: Tab) {
        while (depth > 1) back()
        tab = next
    }

    fun dial(value: String) {
        show(Tab.CALLS)
        number.edit { replace(0, length, value) }
        keypad = true
    }

    fun save(state: Bundle) =
        state.putBundle(
            KEY,
            encodeToSavedState(
                Place(open.associate { it.id to it.route }, tab, number.text.toString(), keypad)
            ),
        )

    @Serializable
    private data class Place(
        val stack: Map<Int, Route>,
        val tab: Tab,
        val number: String,
        val keypad: Boolean,
    )

    private companion object {
        const val KEY = "place"
    }
}

internal val LocalNavigator = staticCompositionLocalOf<Navigator> { error("No navigator here") }
