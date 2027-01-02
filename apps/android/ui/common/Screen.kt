package moe.dov.telesim.phonecontrol

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect
import moe.dov.telesim.R

private val BarHeight = 56.dp
private val MaxContentWidth = 640.dp

/** Height a page must keep free at its bottom, such as for the tab bar floating over it. */
internal val LocalBottomSpace = compositionLocalOf { 0.dp }

/**
 * A page: a list that scrolls below a floating bar. Top-level pages start with a large title that
 * scrolls away and then shows up small in the bar; pages with a way back keep it there.
 *
 * @param floating glass that belongs to this page, drawn over the list
 */
@Composable
internal fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    floating: @Composable BoxScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val state = rememberLazyListState()
    val edge = contentEdge()
    val top = WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues()
    Floor(
        Modifier.imePadding(),
        floating = {
            TopBar(title, edge, onBack, { state.scrolled(large = onBack == null) }, actions)
            floating()
        },
    ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state,
            contentPadding =
                PaddingValues(
                    start = edge,
                    end = edge,
                    top = top.calculateTopPadding() + if (onBack == null) 8.dp else 72.dp,
                    bottom = bottomEdge() + LocalBottomSpace.current + 20.dp,
                ),
        ) {
            if (onBack == null)
                item(key = "title", contentType = "title") {
                    Text(
                        title,
                        Modifier.heightIn(min = BarHeight)
                            .padding(top = 4.dp, bottom = 12.dp)
                            .semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge,
                    )
                }
            content()
        }
    }
}

/** Draws [content] on the page's ground and hands it to the glass in [floating] to refract. */
@Composable
internal fun Floor(
    modifier: Modifier = Modifier,
    floating: @Composable BoxScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    val ground = MaterialTheme.colorScheme.background
    val backdrop = rememberLayerBackdrop {
        drawRect(ground)
        drawContent()
    }
    Box(modifier.fillMaxSize().background(ground)) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) { content() }
        CompositionLocalProvider(LocalBackdrop provides backdrop) { floating() }
    }
}

@Composable
internal fun BoxScope.TopBar(
    title: String,
    edge: Dp,
    onBack: (() -> Unit)?,
    /** 0 with the page at its top, 1 once content runs below the bar. */
    scrolled: () -> Float,
    actions: @Composable RowScope.() -> Unit = {},
    lead: @Composable () -> Unit = {},
) {
    val inset = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    Box(
        Modifier.align(Alignment.TopCenter)
            .fillMaxWidth()
            .topFade(scrolled)
            .windowInsetsPadding(inset.only(WindowInsetsSides.Top))
            .height(BarHeight + 16.dp)
    )
    Row(
        Modifier.align(Alignment.TopCenter)
            .fillMaxWidth()
            .windowInsetsPadding(inset.only(WindowInsetsSides.Top))
            .padding(horizontal = edge)
            .padding(top = 8.dp)
            .height(BarHeight),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) GlassIconButton(R.drawable.ic_arrow_back, "返回", onBack)
        lead()
        Text(
            title,
            Modifier.weight(1f)
                .padding(start = if (onBack == null) 0.dp else 6.dp)
                .then(
                    if (onBack == null)
                        Modifier.graphicsLayer {
                            alpha = scrolled()
                            translationY = (1f - alpha) * 10.dp.toPx()
                        }
                    else Modifier.semantics { heading() }
                ),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/** Content dissolves below the status bar instead of hitting a hard edge. */
@Composable
internal fun Modifier.topFade(strength: () -> Float): Modifier {
    val ground = MaterialTheme.colorScheme.background
    if (Build.VERSION.SDK_INT < 33)
        return drawBehind {
            drawRect(
                Brush.verticalGradient(
                    0f to ground,
                    0.72f to ground.copy(alpha = 0.95f),
                    1f to ground.copy(alpha = 0f),
                ),
                alpha = strength(),
            )
        }
    return graphicsLayer { alpha = strength() }
        .drawPlainBackdrop(
            LocalBackdrop.current,
            shape = { RectangleShape },
            effects = {
                blur(6.dp.toPx())
                runtimeShaderEffect("TopFade", TOP_FADE, "content") {
                    setFloatUniform("height", size.height)
                    setColorUniform("ground", ground)
                }
            },
        )
}

private const val TOP_FADE =
    """
uniform shader content;
uniform float height;
layout(color) uniform half4 ground;

half4 main(float2 at) {
    // Covers the row with the title, then lets go of the content below it.
    float solid = smoothstep(height, height * 0.72, at.y);
    return mix(content.eval(at), ground, 0.86) * solid;
}"""

/** How far the bar has to cover for content that has scrolled below it. */
internal fun LazyListState.scrolled(large: Boolean): Float =
    when {
        firstVisibleItemIndex > 0 -> 1f
        large -> ((firstVisibleItemScrollOffset - 48f) / 72f).coerceIn(0f, 1f)
        else -> (firstVisibleItemScrollOffset / 48f).coerceIn(0f, 1f)
    }

/** Side margins that keep lines readable on wide screens. */
@Composable
internal fun contentEdge(): Dp {
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return maxOf(16.dp, (width - MaxContentWidth) / 2)
}

@Composable
internal fun bottomEdge(): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
