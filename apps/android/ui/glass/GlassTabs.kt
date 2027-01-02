package moe.dov.telesim.phonecontrol

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val Inset = 4.dp
private const val PILL = 0.08f

/**
 * A glass bar with a lens over the selected tab. The lens can be dragged, and shows the tabs below
 * it in their lit state: a second, invisible row is what it refracts. Adapted from the bottom tabs
 * of Kyant's Backdrop samples.
 *
 * @param tab draws one tab, in its selected look when `lit`
 */
@Composable
internal fun GlassTabs(
    count: Int,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 64.dp,
    tab: @Composable (index: Int, lit: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lensState = remember(scope, count) { Lens(scope, selected, count - 1) }
    val select by rememberUpdatedState(onSelect)
    LaunchedEffect(lensState, selected) { lensState.moveTo(selected) }
    val lit = rememberLayerBackdrop()
    val side = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val dark = MaterialTheme.palette.dark
    // Every layer of glass costs time while the page below scrolls. At rest the lens looks like a
    // plain pill, so it is one.
    val resting by remember(lensState) { derivedStateOf { !blurs || lensState.held == 0f } }
    val pill =
        when {
            !blurs -> MaterialTheme.colorScheme.primaryContainer
            dark -> Color.White.copy(alpha = PILL)
            else -> Color.Black.copy(alpha = PILL)
        }
    val moving = Modifier.drawWithContent { if (!resting) drawContent() }
    Box(modifier.height(height), contentAlignment = Alignment.CenterStart) {
        Row(
            Modifier.glass(ControlShape, Glass.BAR)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(Inset)
                .selectableGroup()
        ) {
            for (index in 0 until count) {
                val marked = resting && index == selected
                Cell(
                    Modifier.weight(1f)
                        .clip(ControlShape)
                        .then(if (marked) Modifier.background(pill) else Modifier)
                        .selectable(
                            selected = index == selected,
                            interactionSource = null,
                            indication = null,
                            role = Role.Tab,
                            onClick = { select(index) },
                        ),
                    marked,
                ) {
                    tab(index, marked)
                }
            }
        }
        if (!blurs) return@Box
        Row(
            Modifier.clearAndSetSemantics {}
                .alpha(0f)
                .then(moving)
                .layerBackdrop(lit)
                .glass(ControlShape, Glass.BAR)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(Inset)
        ) {
            for (index in 0 until count) Cell(Modifier.weight(1f), true) { tab(index, true) }
        }
        Box(
            Modifier.padding(Inset)
                .graphicsLayer { translationX = side * lensState.position * size.width }
                .pointerInput(lensState, side) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        lensState.hold()
                        while (true) {
                            val change =
                                awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                    ?: break
                            if (!change.pressed) break
                            lensState.drag(side * change.positionChange().x / size.width)
                            change.consume()
                        }
                        select(lensState.settle())
                    }
                }
                .then(moving)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(LocalBackdrop.current, lit),
                    shape = { ControlShape },
                    effects = {
                        lens(
                            10.dp.toPx() * lensState.held,
                            14.dp.toPx() * lensState.held,
                            chromaticAberration = true,
                        )
                    },
                    highlight = { Highlight.Default.copy(alpha = lensState.held) },
                    shadow = { Shadow(alpha = lensState.held) },
                    innerShadow = {
                        InnerShadow(radius = 8.dp * lensState.held, alpha = lensState.held)
                    },
                    layerBlock = {
                        val swell = lerp(1f, 1.22f, lensState.held)
                        // Stretches along its way, as a drop would.
                        val speed = (lensState.speed * 0.03f).coerceIn(-0.18f, 0.18f)
                        scaleX = swell / (1f - abs(speed))
                        scaleY = swell * (1f - abs(speed) * 0.4f)
                    },
                    onDrawSurface = {
                        drawRect(
                            if (dark) Color.White else Color.Black,
                            alpha = PILL * (1f - lensState.held),
                        )
                    },
                )
                .fillMaxWidth(1f / count)
                .fillMaxHeight()
        )
    }
}

@Composable
private fun Cell(modifier: Modifier, lit: Boolean, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val color =
            if (lit) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        CompositionLocalProvider(LocalContentColor provides color, content = content)
    }
}

@Stable
private class Lens(private val scope: CoroutineScope, initial: Int, private val last: Int) {
    private val place = Animatable(initial.toFloat(), 0.001f)
    private val grip = Animatable(0f, 0.001f)
    private var touched = false

    val position: Float
        get() = place.value

    /** From 0, a flat marker, to 1, a raised drop of glass. */
    val held: Float
        get() = grip.value

    /** In tabs per second. */
    val speed: Float
        get() = place.velocity

    suspend fun moveTo(index: Int) {
        if (touched || place.targetValue == index.toFloat()) return
        scope.launch { grip.animateTo(1f, spring(1f, 900f)) }
        place.animateTo(index.toFloat(), spring(0.8f, 420f))
        grip.animateTo(0f, spring(1f, 500f))
    }

    fun hold() {
        touched = true
        scope.launch { grip.animateTo(1f, spring(0.7f, 700f)) }
    }

    fun drag(tabs: Float) {
        val target = (place.targetValue + tabs).coerceIn(0f, last.toFloat())
        scope.launch { place.animateTo(target, Motion.follow()) }
    }

    /** Lets go over the nearest tab, and returns it. */
    fun settle(): Int {
        val index = place.targetValue.roundToInt()
        touched = false
        scope.launch {
            place.animateTo(index.toFloat(), spring(0.8f, 420f))
            grip.animateTo(0f, spring(1f, 500f))
        }
        return index
    }
}
