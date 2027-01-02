package moe.dov.telesim.phonecontrol

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/** A floating button. Tinted ones carry a meaning, such as green for a call; most are clear. */
@Composable
internal fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable RowScope.() -> Unit,
) {
    val press = rememberPress()
    val clear = tint == Color.Unspecified
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .glass(
                ControlShape,
                tint =
                    when {
                        !clear -> tint
                        // Lighter than what is below, or it would look like a hole.
                        MaterialTheme.palette.dark ->
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        else -> MaterialTheme.colorScheme.surfaceContainerLow
                    },
                cover = if (clear) Glass.CONTROL.cover() else 0.9f,
                press = press.takeIf { enabled },
            )
            .clickable(
                interactionSource = null,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (enabled) press.gestures else Modifier)
            .defaultMinSize(48.dp, 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
internal fun GlassIconButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    size: Dp = 48.dp,
) {
    GlassButton(onClick, modifier.size(size), enabled, tint, contentColor) {
        Icon(painterResource(icon), label, Modifier.padding((size - 24.dp) / 4).size(24.dp))
    }
}

/**
 * Only draws: the row around it is what gets toggled, and lends its [interactions]. While it is
 * held the thumb turns to glass and bends the track below.
 */
@Composable
internal fun GlassSwitch(checked: Boolean, enabled: Boolean, interactions: InteractionSource) {
    val pressed by interactions.collectIsPressedAsState()
    val position = animateFloatAsState(if (checked) 1f else 0f, spring(0.75f, 500f))
    val held = animateFloatAsState(if (pressed && enabled) 1f else 0f, spring(0.7f, 600f))
    val off = MaterialTheme.colorScheme.surfaceContainerHighest
    val on = MaterialTheme.colorScheme.primary
    val thumb = if (MaterialTheme.palette.dark && checked) Color(0xFF00391B) else Color.White
    val side = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val track = rememberLayerBackdrop()
    Box(
        Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.layerBackdrop(track)
                .clip(ControlShape)
                .drawBehind { drawRect(lerp(off, on, position.value)) }
                .size(56.dp, 30.dp)
        )
        Box(
            Modifier.padding(horizontal = 3.dp)
                .graphicsLayer { translationX = side * position.value * 22.dp.toPx() }
                .drawBackdrop(
                    backdrop = track,
                    shape = { ControlShape },
                    effects = {
                        blur(4.dp.toPx() * (1f - held.value))
                        lens(
                            6.dp.toPx() * held.value,
                            10.dp.toPx() * held.value,
                            chromaticAberration = true,
                        )
                    },
                    highlight = { Highlight.Ambient.copy(alpha = held.value) },
                    shadow = { Shadow(radius = 4.dp, color = Color.Black.copy(alpha = 0.12f)) },
                    layerBlock = {
                        scaleX = lerp(1f, 1.4f, held.value)
                        scaleY = lerp(1f, 1.3f, held.value)
                    },
                    onDrawSurface = {
                        drawRect(thumb.copy(alpha = if (blurs) 1f - 0.85f * held.value else 1f))
                    },
                )
                .size(28.dp, 24.dp)
        )
    }
}
