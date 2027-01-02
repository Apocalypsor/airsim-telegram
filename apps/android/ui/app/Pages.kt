package moe.dov.telesim.phonecontrol

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/** @param id stays the same when Android restarts the activity, so the page finds its state */
@Stable
internal class Page(val id: Int, val route: Route, val below: Page?, shown: Float) {
    /** From 0, off to the side, to 1, in place. */
    val shown = Animatable(shown)

    /** How far a back gesture has pulled the page away, up to 1. */
    var pull by mutableFloatStateOf(0f)

    /** Closed already, and only on its way out. */
    var leaving by mutableStateOf(false)

    /** The same while it leaves, so the page ends up where it came from. */
    private val lift: Float
        get() = pull * shown.value

    /** How far the page is off to the side, in widths of the screen. */
    val off: Float
        get() = 1f - shown.value + lift / 5f

    val scale: Float
        get() = 1f - 0.12f * lift

    /** The avatars in the lists of this page. */
    val avatars = HashMap<String, LayoutCoordinates>()

    /** The avatar that the page above has taken, and that page. */
    var guest by mutableStateOf<Pair<String, Page>?>(null)

    /** How much is left to see of the page below, as its opposite. */
    val cover: Float
        get() = (shown.value * (1f - 1.6f * pull)).coerceIn(0f, 1f)

    /** Nothing of the page below can be seen. */
    val covers: Boolean
        get() = !leaving && pull == 0f && shown.value == 1f
}

/**
 * The open pages on top of each other. The ones below stay as they are and are only hidden, so
 * going back shows them at once instead of building them again during the animation.
 */
@Composable
internal fun Pages(navigator: Navigator, content: @Composable (Route) -> Unit) {
    val scope = rememberCoroutineScope()
    PredictiveBackHandler(navigator.depth > 1) { gesture ->
        val page = navigator.top
        try {
            gesture.collect { page.pull = it.progress }
            navigator.back()
        } catch (cancelled: CancellationException) {
            scope.launch {
                animate(page.pull, 0f, animationSpec = Motion.move()) { value, _ ->
                    page.pull = value
                }
            }
            throw cancelled
        }
    }
    val pages = navigator.pages
    for ((index, page) in pages.withIndex()) key(page.id) {
        val above = pages.drop(index + 1)
        val hidden by remember(above) { derivedStateOf { above.any { it.covers } } }
        LaunchedEffect(page.leaving) {
            page.shown.animateTo(if (page.leaving) 0f else 1f, Motion.cover())
            if (page.leaving) pages -= page
        }
        Kept(
            shown = { !hidden },
            top = page === navigator.top,
            front = above.isEmpty(),
            // Also while a gesture pulls the page above, or there would be no edge to see.
            shade = { 0.12f * (above.maxOfOrNull { it.shown.value } ?: 0f) },
            move = {
                translate(left = (page.off - above.cover() / 4f) * size.width)
                scale(page.scale, page.scale)
            },
        ) {
            CompositionLocalProvider(LocalPage provides page) { content(page.route) }
        }
    }
}

private fun List<Page>.cover() = maxOfOrNull { it.cover } ?: 0f

/**
 * Keeps [content] while it is out of sight, without measuring or drawing it.
 *
 * It moves while being drawn, as one picture. Were it moved by the layout, every piece of glass in
 * it would look up its new place and filter what is behind it again, in each frame.
 *
 * @param top whether this is what the user has chosen to see, even if it is still arriving
 * @param front whether nothing else is in sight, so the content may be busy
 */
@Composable
internal fun Kept(
    shown: () -> Boolean,
    top: Boolean,
    front: Boolean,
    move: DrawTransform.() -> Unit,
    alpha: () -> Float = { 1f },
    shade: () -> Float = { 0f },
    content: @Composable () -> Unit,
) {
    val focus = LocalFocusManager.current
    if (!front) LaunchedEffect(Unit) { focus.clearFocus() }
    Box(
        Modifier.layout { measurable, constraints ->
                if (!shown()) return@layout layout(constraints.maxWidth, constraints.maxHeight) {}
                val content = measurable.measure(constraints)
                layout(content.width, content.height) { content.place(0, 0) }
            }
            .drawWithContent {
                withTransform(move) {
                    this@drawWithContent.drawContent()
                    drawRect(Color.Black, alpha = shade())
                }
            }
            .graphicsLayer {
                this.alpha = alpha()
                // Nothing changes in there while it is pushed aside, so it is drawn only once.
                if (!front) compositingStrategy = CompositingStrategy.Offscreen
            }
    ) {
        CompositionLocalProvider(
            LocalOnTop provides (top && LocalOnTop.current),
            LocalLifecycleOwner provides
                rememberLifecycleOwner(
                    if (front) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
                ),
            content = content,
        )
    }
}

/** Whether this content is what the user has chosen to see, rather than kept for later. */
internal val LocalOnTop = compositionLocalOf { true }

/** The page this content belongs to. */
internal val LocalPage = staticCompositionLocalOf<Page> { error("No page here") }

/** An avatar in a list, which flies to the top of the page that the list opens. */
@Composable
internal fun Modifier.departing(key: String): Modifier {
    val page = LocalPage.current
    DisposableEffect(page, key) { onDispose { page.avatars -= key } }
    return onPlaced { page.avatars[key] = it }
        .graphicsLayer {
            val guest = page.guest
            alpha = if (guest?.first == key && guest.second.shown.value > 0f) 0f else 1f
        }
}

/** Where such an avatar lands. Without one in the list below it arrives together with its page. */
@Composable
internal fun Modifier.arriving(key: String): Modifier {
    val page = LocalPage.current
    val below = page.below ?: return this
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(page, key) {
        below.guest = key to page
        onDispose { if (below.guest?.second === page) below.guest = null }
    }
    return onPlaced { place[0] = it }
        // So that only the avatar is drawn again on its way.
        .graphicsLayer()
        .drawWithContent {
            val way = 1f - page.shown.value
            val from = below.avatars[key]?.takeIf { it.isAttached }
            val to = place[0]
            if (way == 0f || from == null || to == null) return@drawWithContent drawContent()
            val start = from.localToRoot(Offset.Zero) - to.localToRoot(Offset.Zero)
            val grown = lerp(1f, from.size.width / size.width, way)
            withTransform({
                // The page itself is still off by its own way.
                translate(
                    start.x * way - page.off * from.findRootCoordinates().size.width,
                    start.y * way,
                )
                scale(grown, grown, Offset.Zero)
            }) {
                this@drawWithContent.drawContent()
            }
        }
}
