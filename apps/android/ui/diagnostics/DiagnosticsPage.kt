package moe.dov.telesim.phonecontrol

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.dov.telesim.R
import moe.dov.telesim.phonecontrol.CallDiagnosticFlow.State

/** The line of the status page turned upright: every stop a call passes, and where it got stuck. */
@Composable
internal fun DiagnosticsPage() {
    val activity = LocalActivity.current ?: return
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val calls = polled { CallDiagnostics.snapshots() }
    val live = CallDiagnosticFlow.select(calls, false)
    val last = CallDiagnosticFlow.select(calls, true)
    // Null follows the calls: into the live view when one starts, into the past when it ends.
    var past by remember(live?.sequence()) { mutableStateOf<Boolean?>(null) }
    val history = past ?: (live == null && last != null)
    val call = if (history) last else live
    var stop by remember { mutableStateOf<CallDiagnosticFlow.Node?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { CallDiagnostics.load(activity) {} }

    Screen(
        "通话诊断",
        onBack = navigator::back,
        actions = {
            GlassIconButton(
                R.drawable.ic_refresh,
                "重新检测",
                {
                    refreshing = true
                    CallDiagnostics.refresh(activity) {
                        refreshing = false
                        overlays.notify("已重新检测")
                    }
                },
                enabled = !refreshing,
            )
            GlassIconButton(
                R.drawable.ic_share,
                "导出诊断",
                { scope.export(activity, overlays) },
            )
        },
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!history, { past = false }, { Text("当前通话") }, shape = ControlShape)
                FilterChip(history, { past = true }, { Text("上一通") }, shape = ControlShape)
            }
        }
        item { if (call == null) Idle(history) else Summary(call) }
        if (call != null)
            item {
                Group(Modifier.padding(top = 12.dp), lineStart = 0.dp, lines = false) {
                    call.nodes().forEachIndexed { index, node ->
                        Stop(node, index == 0, index == call.nodes().lastIndex) { stop = node }
                    }
                }
            }
    }
    Sheet(stop, stop?.let(CallFlowPresentation::title).orEmpty(), { stop = null }) { node ->
        Evidence(node, call) { stop = it }
    }
}

internal fun CoroutineScope.export(activity: Activity, overlays: Overlays) = launch {
    val report =
        withContext(Dispatchers.IO) {
            CallDiagnostics.export(activity) + "\n\n" + BridgeLog.read()
        }
    activity.share(overlays, "TeleSIM 通话流程与诊断", "导出流程与诊断日志", report)
}

@Composable
private fun Idle(history: Boolean) {
    if (history) {
        Outcome(State.WAITING, "还没有上一通", "通话结束后会自动留下记录。")
        return
    }
    val bridge = ShizukuBridgeManager.get(LocalContext.current)
    val health = polled {
        bridge.refreshBridgeStatus()
        AgentAudioCompatibility.evaluate(bridge.freshAudioHealthReport(), false)
    }
    val state =
        when (health.level()) {
            AgentAudioCompatibility.Level.OBSERVED -> State.OK
            AgentAudioCompatibility.Level.INCOMPATIBLE -> State.ERROR
            AgentAudioCompatibility.Level.ATTENTION -> State.WARNING
            else -> State.WAITING
        }
    Outcome(state, health.title(), "来电和呼出都会自动检测。\n${health.details()}")
}

@Composable
private fun Summary(call: CallDiagnosticFlow.Snapshot) {
    val result = CallFlowPresentation.summary(call)
    val facts =
        listOf(
            call.direction(),
            call.transport(),
            CallFlowPresentation.duration(call.elapsed()),
            if (call.ended()) "已结束" else "正在检测",
        )
    Outcome(result.state(), result.title(), facts.joinToString(" · "))
}

@Composable
private fun Outcome(state: State, title: String, text: String) {
    Row(
        Modifier.padding(top = 8.dp)
            .fillMaxWidth()
            .clip(CardShape)
            .background(
                if (state == State.ERROR) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.surfaceContainerLow
            )
            .padding(18.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            painterResource(state.icon()),
            CallFlowPresentation.state(state),
            Modifier.padding(top = 3.dp).size(24.dp),
            tint = state.color(),
        )
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge)
            SelectionContainer {
                Text(
                    text,
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun Stop(
    node: CallDiagnosticFlow.Node,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
) {
    val state = node.state()
    val color = state.color()
    val fault = state == State.ERROR || state == State.WARNING
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "查看检测依据", onClick = onClick)
            .height(54.dp)
            .padding(horizontal = 16.dp)
            .semantics { contentDescription = CallFlowPresentation.state(state) },
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(24.dp).fillMaxHeight().drawBehind {
                val gap = 15.dp.toPx()
                val stroke = 3.dp.toPx()
                val middle = size.height / 2
                // Dashed until the call has been there, like the line that is still connecting.
                val passed = state == State.OK || fault
                val dashes = PathEffect.dashPathEffect(floatArrayOf(stroke, 2 * stroke))
                fun part(from: Float, to: Float) =
                    drawLine(
                        color,
                        Offset(size.width / 2, from),
                        Offset(size.width / 2, to),
                        stroke,
                        StrokeCap.Round,
                        dashes.takeIf { !passed },
                    )
                if (!first) part(0f, middle - gap)
                // A fault breaks the line below it.
                if (!last && state != State.ERROR) part(middle + gap, size.height)
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(state.icon()), null, Modifier.size(22.dp), tint = color)
        }
        Text(
            CallFlowPresentation.title(node),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        if (state != State.OK)
            Text(
                CallFlowPresentation.state(state),
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
    }
}

@Composable
private fun Evidence(
    node: CallDiagnosticFlow.Node,
    call: CallDiagnosticFlow.Snapshot?,
    onOpen: (CallDiagnosticFlow.Node) -> Unit,
) {
    Column(Modifier.padding(horizontal = 12.dp)) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(node.evidence(), style = MaterialTheme.typography.bodyLarge)
                if (node.previousIssue().isNotBlank() && node.previousIssue() != node.evidence())
                    Text("之前的异常：${node.previousIssue()}")
                val changed =
                    if (node.changedAt() <= 0) ""
                    else "，通话开始后 ${CallFlowPresentation.duration(node.changedAt())} 变成这样"
                Text(
                    "${node.id()} ${CallFlowPresentation.state(node.state())}$changed",
                    style = MaterialTheme.typography.bodySmall,
                    color = node.state().color(),
                )
            }
        }
        val cause = call?.let { CallFlowPresentation.relatedFailure(it, node) } ?: return@Column
        PlainButton(
            "查看${CallFlowPresentation.title(cause)}的异常",
            { onOpen(cause) },
            Modifier.padding(top = 16.dp).fillMaxWidth(),
            Tone.TONAL,
        )
    }
}

@Composable
internal fun State.color(): Color =
    when (this) {
        State.ERROR -> MaterialTheme.colorScheme.error
        State.WARNING -> MaterialTheme.palette.warning
        State.OK,
        State.RUNNING -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

private fun State.icon() =
    when (this) {
        State.ERROR -> R.drawable.ic_error
        State.WARNING -> R.drawable.ic_warning
        State.OK -> R.drawable.ic_check_circle
        State.RUNNING -> R.drawable.ic_schedule
        State.SKIPPED -> R.drawable.ic_do_not_disturb_on
        State.WAITING -> R.drawable.ic_hourglass_empty
    }
