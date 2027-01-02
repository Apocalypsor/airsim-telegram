package moe.dov.telesim.phonecontrol

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import kotlin.math.abs
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the floating controls of a screen refract: everything drawn below them. */
internal val LocalBackdrop = staticCompositionLocalOf<Backdrop> { error("No backdrop here") }

internal enum class Glass(
    val blur: Dp,
    /** How far in from the edge the light bends, and by how much. */
    val rim: Dp,
    val bend: Dp,
    /** How much of the tint covers the content, so text stays readable on top of anything. */
    val cover: Float,
) {
    CONTROL(blur = 3.dp, rim = 12.dp, bend = 24.dp, cover = 0.58f),
    BAR(blur = 8.dp, rim = 20.dp, bend = 28.dp, cover = 0.62f),
    PANEL(blur = 20.dp, rim = 24.dp, bend = 40.dp, cover = 0.8f);

    /** Blur needs Android 12 and refraction Android 13; without them the cover does the work. */
    fun cover(): Float =
        when {
            Build.VERSION.SDK_INT >= 33 -> cover
            Build.VERSION.SDK_INT >= 31 -> cover.coerceAtLeast(0.78f)
            else -> 0.96f
        }
}

internal val blurs = Build.VERSION.SDK_INT >= 31

@Composable
internal fun Modifier.glass(
    shape: Shape,
    kind: Glass = Glass.CONTROL,
    tint: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    cover: Float = kind.cover(),
    press: Press? = null,
): Modifier {
    val dark = MaterialTheme.palette.dark
    val solid = cover == 1f
    return drawBackdrop(
            // Nothing shows through, so there is nothing to filter either.
            backdrop = if (solid) emptyBackdrop() else LocalBackdrop.current,
            shape = { shape },
            effects = {
                if (solid) return@drawBackdrop
                vibrancy()
                blur(kind.blur.toPx())
                lens(kind.rim.toPx(), kind.bend.toPx())
            },
            highlight = { if (dark) Highlight.Ambient else Highlight.Default },
            shadow = {
                Shadow(radius = 20.dp, color = Color.Black.copy(alpha = if (dark) 0.3f else 0.1f))
            },
            layerBlock = press?.let { { it.deform(this) } },
            onDrawSurface = { drawRect(tint.copy(alpha = cover)) },
        )
        .then(press?.glow ?: Modifier)
}

/**
 * A glass control gives a little under the finger and leans towards it. Adapted from the samples of
 * Kyant's Backdrop.
 */
@Stable
internal class Press(private val scope: CoroutineScope) {
    private val amount = Animatable(0f, 0.001f)
    private val finger = Animatable(Offset.Zero, Offset.VectorConverter)
    private var start = Offset.Zero

    fun deform(layer: GraphicsLayerScope) =
        with(layer) {
            val pull = finger.value - start
            val reach = size.minDimension
            translationX = reach * tanh(0.05f * pull.x / reach)
            translationY = reach * tanh(0.05f * pull.y / reach)
            val swell = 4.dp.toPx() / size.height * amount.value
            val lean = 3.dp.toPx() / size.maxDimension / size.maxDimension
            scaleX = 1f + swell + lean * abs(pull.x).coerceAtMost(size.maxDimension)
            scaleY = 1f + swell + lean * abs(pull.y).coerceAtMost(size.maxDimension)
        }

    /** Light gathers where the finger is. */
    val glow: Modifier = Modifier.drawWithContent {
        val strength = amount.value
        if (strength > 0f)
            drawRect(
                Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.22f * strength), Color.Transparent),
                    center = finger.value,
                    radius = size.maxDimension,
                ),
                blendMode = BlendMode.Plus,
            )
        drawContent()
    }

    /** Only watches, so clicks still reach the control. */
    val gestures: Modifier =
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down =
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                start = down.position
                scope.launch { finger.snapTo(start) }
                scope.launch { amount.animateTo(1f, spring(0.6f, 700f)) }
                while (true) {
                    val change =
                        awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull {
                            it.id == down.id
                        } ?: break
                    if (!change.pressed) break
                    scope.launch { finger.snapTo(change.position) }
                }
                scope.launch { amount.animateTo(0f, spring(0.5f, 300f)) }
                scope.launch { finger.animateTo(start, spring(0.5f, 300f)) }
            }
        }
}

@Composable
internal fun rememberPress(): Press {
    val scope = rememberCoroutineScope()
    return remember(scope) { Press(scope) }
}
