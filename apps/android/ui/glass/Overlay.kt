package moe.dov.telesim.phonecontrol

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Sheets, dialogs and notices live in the window of the app, above its pages: glass can only
 * refract what belongs to the same window.
 */
@Stable
internal class Overlays {
    val panels = mutableStateListOf<Panel>()
    var notice by mutableStateOf<Notice?>(null)
        private set

    val covered: Boolean
        get() = panels.any { it.open }

    fun notify(text: String) {
        notice = Notice(text)
    }

    fun clear(shown: Notice) {
        if (notice === shown) notice = null
    }

    /** Compared by identity, so saying the same thing twice shows it twice. */
    class Notice(val text: String)
}

@Stable
internal class Panel(val centered: Boolean) {
    var open by mutableStateOf(false)
    var title by mutableStateOf("")
    var dismiss: () -> Unit by mutableStateOf({})
    var body: @Composable ColumnScope.() -> Unit by mutableStateOf({})
}

internal val LocalOverlays = staticCompositionLocalOf<Overlays> { error("No overlay host here") }

@Composable
internal fun OverlayHost(overlays: Overlays, content: @Composable () -> Unit) {
    val ground = MaterialTheme.colorScheme.background
    val backdrop = rememberLayerBackdrop {
        drawRect(ground)
        drawContent()
    }
    CompositionLocalProvider(LocalOverlays provides overlays, LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.layerBackdrop(backdrop)
                    // A panel in front hides the page from screen readers as well.
                    .then(if (overlays.covered) Modifier.clearAndSetSemantics {} else Modifier)
            ) {
                content()
            }
            for (panel in overlays.panels) key(panel) { PanelLayer(panel) }
            NoticeLayer(overlays)
        }
    }
}

/** A panel that rises from the bottom while [value] is set. */
@Composable
internal fun <T : Any> Sheet(
    value: T?,
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(T) -> Unit,
) = Hosted(value, title, centered = false, onDismiss, content)

/** A question that has to be answered before anything else, in the middle of the screen. */
internal class Question(
    val title: String,
    val text: String,
    val confirm: String,
    /** Null when there is nothing to decide, only something to read. */
    val cancel: String? = "取消",
    val danger: Boolean = false,
    /** A third way out, such as looking at the details first. */
    val other: Pair<String, () -> Unit>? = null,
    val onCancel: () -> Unit = {},
    val onConfirm: () -> Unit = {},
)

@Composable
internal fun Ask(question: Question?, onDismiss: () -> Unit) =
    Hosted(
        question,
        question?.title.orEmpty(),
        centered = true,
        onDismiss = {
            question?.onCancel?.invoke()
            onDismiss()
        },
    ) { asked ->
        SelectionContainer {
            Text(
                asked.text,
                Modifier.padding(bottom = 20.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        DialogActions(
            confirm = asked.confirm,
            danger = asked.danger,
            onConfirm = {
                onDismiss()
                asked.onConfirm()
            },
            cancel = asked.cancel,
            onCancel = {
                onDismiss()
                asked.onCancel()
            },
            other =
                asked.other?.let { (label, action) ->
                    label to
                        {
                            onDismiss()
                            action()
                        }
                },
        )
    }

/** A dialog with a form of its own. */
@Composable
internal fun <T : Any> Dialog(
    value: T?,
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(T) -> Unit,
) = Hosted(value, title, centered = true, onDismiss, content)

@Composable
internal fun DialogActions(
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    danger: Boolean = false,
    cancel: String? = "取消",
    other: Pair<String, () -> Unit>? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        other?.let { (label, action) ->
            PlainButton(label, action, Modifier.fillMaxWidth(), Tone.TONAL)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (cancel != null) PlainButton(cancel, onCancel, Modifier.weight(1f), Tone.TONAL)
            PlainButton(
                confirm,
                onConfirm,
                Modifier.weight(1f),
                if (danger) Tone.DANGER else Tone.PRIMARY,
            )
        }
    }
}

@Composable
internal fun SheetAction(
    @DrawableRes icon: Int,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth()
            .clip(CardShape)
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = color)
        Text(label, color = color, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun SheetChoice(label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(CardShape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail.isNotEmpty())
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

@Composable
private fun <T : Any> Hosted(
    value: T?,
    title: String,
    centered: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    val overlays = LocalOverlays.current
    val panel = remember { Panel(centered) }
    val onTop = LocalOnTop.current
    DisposableEffect(overlays, panel) {
        overlays.panels += panel
        onDispose { overlays.panels -= panel }
    }
    SideEffect {
        panel.open = value != null && onTop
        // Keeps showing the last value while it leaves.
        if (value != null) {
            panel.title = title
            panel.dismiss = onDismiss
            panel.body = { content(value) }
        }
    }
}

@Composable
private fun PanelLayer(panel: Panel) {
    BackHandler(panel.open) { panel.dismiss() }
    AnimatedVisibility(
        panel.open,
        enter = fadeIn(Motion.arrive()),
        exit = fadeOut(Motion.leave(160)),
    ) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .pointerInput(panel) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            if (event.changes.all { it.previousPressed && !it.pressed })
                                panel.dismiss()
                        }
                    }
                }
        )
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (panel.centered) DialogPanel(panel) else SheetPanel(panel)
    }
}

@Composable
private fun BoxScope.DialogPanel(panel: Panel) {
    AnimatedVisibility(
        panel.open,
        Modifier.align(Alignment.Center),
        enter = fadeIn(Motion.arrive(180)) + scaleIn(Motion.move(), initialScale = 0.9f),
        exit = fadeOut(Motion.leave()) + scaleOut(Motion.leave(), targetScale = 0.96f),
    ) {
        Column(
            Modifier.padding(24.dp)
                .widthIn(max = 420.dp)
                .panelSemantics(panel)
                .glass(PanelShape, Glass.PANEL)
                .pointerInput(Unit) {}
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp)
        ) {
            Text(
                panel.title,
                Modifier.padding(bottom = 10.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            panel.body(this)
        }
    }
}

@Composable
private fun BoxScope.SheetPanel(panel: Panel) {
    val pull = remember(panel.open) { Pull(panel) }
    AnimatedVisibility(
        panel.open,
        Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(Motion.move()) { it + it / 8 },
        exit = slideOutVertically(Motion.leave(200)) { it + it / 8 },
    ) {
        Column(
            Modifier.offset { IntOffset(0, pull.distance.roundToInt()) }
                .padding(8.dp)
                .widthIn(max = 560.dp)
                .panelSemantics(panel)
                .glass(PanelShape, Glass.PANEL)
                .nestedScroll(pull)
                .verticalScroll(rememberScrollState())
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp)
        ) {
            Box(
                Modifier.align(Alignment.CenterHorizontally)
                    .size(36.dp, 4.dp)
                    .clip(ControlShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f))
            )
            Text(
                panel.title,
                Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 8.dp).semantics {
                    heading()
                },
                style = MaterialTheme.typography.titleLarge,
            )
            panel.body(this)
        }
    }
}

/** A sheet follows the finger down from anywhere, once its content is scrolled to the top. */
private class Pull(private val panel: Panel) : NestedScrollConnection {
    var distance by mutableFloatStateOf(0f)
        private set

    override fun onPreScroll(available: Offset, source: NestedScrollSource) =
        if (distance > 0f && available.y < 0f) move(available.y) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        if (source == NestedScrollSource.UserInput && available.y > 0f) move(available.y)
        else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (distance == 0f) return Velocity.Zero
        if (distance > 240f || available.y > 1_200f) panel.dismiss()
        else animate(distance, 0f, animationSpec = Motion.move()) { value, _ -> distance = value }
        return available
    }

    private fun move(by: Float): Offset {
        distance = (distance + by).coerceAtLeast(0f)
        return Offset(0f, by)
    }
}

private fun Modifier.panelSemantics(panel: Panel) = semantics {
    paneTitle = panel.title
    dismiss {
        panel.dismiss()
        true
    }
}

@Composable
private fun BoxScope.NoticeLayer(overlays: Overlays) {
    val notice = overlays.notice
    val context = LocalContext.current
    var shown by remember { mutableStateOf("") }
    if (notice != null && shown != notice.text) SideEffect { shown = notice.text }
    LaunchedEffect(notice) {
        if (notice == null) return@LaunchedEffect
        val reading =
            context
                .getSystemService(AccessibilityManager::class.java)
                .getRecommendedTimeoutMillis(
                    3_500,
                    AccessibilityManager.FLAG_CONTENT_TEXT,
                )
        delay(reading.toLong())
        overlays.clear(notice)
    }
    AnimatedVisibility(
        notice != null,
        Modifier.align(Alignment.BottomCenter)
            .imePadding()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, bottom = 88.dp),
        enter = fadeIn(Motion.arrive(180)) + slideInVertically(Motion.move()) { it },
        exit = fadeOut(Motion.leave()) + slideOutVertically(Motion.leave()) { it / 3 },
    ) {
        val inverse = MaterialTheme.colorScheme.onSurface
        Text(
            notice?.text ?: shown,
            Modifier.widthIn(max = 480.dp)
                .glass(ControlShape, Glass.BAR, tint = inverse, cover = 0.88f)
                .padding(horizontal = 20.dp, vertical = 13.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.background,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
