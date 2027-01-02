package moe.dov.telesim.phonecontrol

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin
import moe.dov.telesim.R

internal enum class Signal {
    BROKEN,
    CONNECTING,
    OPEN,
    /** A call runs over the line. */
    VOICE,
}

/**
 * The line from the phone to Telegram. Its shape says how it stands, so it reads without colour:
 * solid, moving dashes, a gap in the middle, or a wave.
 */
@Composable
internal fun Line(signal: Signal, color: Color, modifier: Modifier) {
    val gap by animateFloatAsState(if (signal == Signal.BROKEN) 1f else 0f, Motion.move())
    val wave by animateFloatAsState(if (signal == Signal.VOICE) 1f else 0f, Motion.move())
    val moving = signal == Signal.CONNECTING || signal == Signal.VOICE
    val running = if (moving) running() else null
    Canvas(modifier) {
        val phase = running?.value ?: 0f
        val middle = size.height / 2
        val stroke = 3.dp.toPx()
        val dash = 7.dp.toPx()
        val style =
            Stroke(
                stroke,
                cap = StrokeCap.Round,
                pathEffect =
                    if (signal == Signal.CONNECTING)
                        PathEffect.dashPathEffect(floatArrayOf(dash, dash), -phase * 2 * dash)
                    else null,
            )
        if (wave > 0.01f) {
            val path = Path().apply { moveTo(0f, middle) }
            val step = 3.dp.toPx()
            var x = 0f
            while (x < size.width) {
                x = (x + step).coerceAtMost(size.width)
                val along = x / size.width
                // Flat at both ends, where it meets the phone and Telegram.
                val height = sin(along * PI).toFloat() * wave * middle * 0.8f
                path.lineTo(x, middle + sin((along * 4 - phase) * 2 * PI).toFloat() * height)
            }
            drawPath(path, color, style = style)
            return@Canvas
        }
        val half = gap * 11.dp.toPx()
        val centre = size.width / 2
        for ((from, to) in listOf(0f to centre - half, size.width to centre + half)) drawLine(
            color,
            Offset(from, middle),
            Offset(to, middle),
            stroke,
            StrokeCap.Round,
            style.pathEffect,
        )
        if (gap > 0.5f) {
            // The two loose ends.
            val end = 5.dp.toPx() * gap
            for (x in listOf(centre - half, centre + half)) drawLine(
                color,
                Offset(x, middle - end),
                Offset(x, middle + end),
                stroke,
                StrokeCap.Round,
            )
        }
    }
}

/** The line with what it connects at either end. */
@Composable
internal fun Connection(signal: Signal, color: Color) {
    Row(
        Modifier.clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        End(R.drawable.ic_smartphone, AndroidAgentIdentity.deviceName().ifBlank { "这台手机" })
        // Level with the icons, not with the names below them.
        Line(signal, color, Modifier.weight(1f).padding(bottom = 22.dp).height(36.dp))
        End(R.drawable.ic_send_filled, "Telegram")
    }
}

@Composable
private fun End(@DrawableRes icon: Int, name: String) {
    Column(
        Modifier.widthIn(max = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(28.dp))
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun running(): State<Float>? {
    // Goes on for hours while there is no connection, so not behind other pages as well.
    if (!LocalOnTop.current) return null
    return rememberInfiniteTransition()
        .animateFloat(0f, 1f, infiniteRepeatable(tween(1_400, easing = LinearEasing)))
}
