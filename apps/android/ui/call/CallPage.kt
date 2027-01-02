package moe.dov.telesim.phonecontrol

import android.telecom.Call
import android.telecom.CallAudioState
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.dov.telesim.R

private val Routes =
    listOf(
        Triple(CallAudioState.ROUTE_EARPIECE, "听筒", R.drawable.ic_hearing),
        Triple(CallAudioState.ROUTE_WIRED_HEADSET, "有线耳机", R.drawable.ic_headphones),
        Triple(CallAudioState.ROUTE_SPEAKER, "扬声器", R.drawable.ic_volume_up),
        Triple(CallAudioState.ROUTE_BLUETOOTH, "蓝牙", R.drawable.ic_bluetooth),
    )

@Composable
internal fun CallPage(wanted: String, actions: CallActions, onEnded: () -> Unit) {
    val context = LocalContext.current
    val now = polled(wanted, interval = 500, on = Dispatchers.Main) { CallView.of(wanted) }
    // The last look stays on screen while the activity closes.
    var call by remember { mutableStateOf(now) }
    LaunchedEffect(now) {
        if (now == null) {
            // Another call may have come in since, and Android hands it to this very screen.
            while (LocalCallController.liveIDs().isNotEmpty()) delay(100)
            return@LaunchedEffect onEnded()
        }
        call = now
        if (now.id != wanted) actions.onSwitch(now.id)
    }
    call?.let {
        val caller = remember(it.id, it.number, it.account) { Caller(context, it) }
        CallScene(it, caller, actions)
    }
}

@Composable
private fun CallScene(call: CallView, caller: Caller, actions: CallActions) {
    var keypad by rememberSaveable { mutableStateOf(false) }
    val keys = keypad && call.active
    var controls by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(call.id) { onPauseOrDispose { actions.stopTone(call.id) } }
    Floor(
        floating = {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                GlassIconButton(
                    R.drawable.ic_expand_more,
                    "收起通话",
                    actions::leave,
                    Modifier.padding(16.dp),
                )
                Column(
                    Modifier.align(Alignment.BottomCenter)
                        .onSizeChanged { controls = it.height }
                        .widthIn(max = 420.dp)
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(36.dp),
                ) {
                    AnimatedContent(
                        if (call.ringing) Controls.NONE
                        else if (keys) Controls.KEYS else Controls.BUTTONS,
                        transitionSpec = {
                            (fadeIn(Motion.arrive()) + scaleIn(Motion.move(), 0.94f)) togetherWith
                                fadeOut(Motion.leave())
                        },
                        contentAlignment = Alignment.BottomCenter,
                    ) { controls ->
                        when (controls) {
                            Controls.NONE -> Box(Modifier.fillMaxWidth())
                            Controls.KEYS -> ToneKeys(call, actions)
                            Controls.BUTTONS -> CallControls(call, actions) { keypad = true }
                        }
                    }
                    CallButtons(call, keys, actions) { keypad = false }
                }
            }
        }
    ) {
        // The caller's colour fills the room, which also gives the glass something to bend.
        val (light) = avatarColors(caller.name, caller.number)
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to light.copy(alpha = 0.75f),
                        0.6f to light.copy(alpha = 0.3f),
                        1f to light.copy(alpha = 0.12f),
                    )
                )
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = 64.dp, bottom = with(LocalDensity.current) { controls.toDp() })
        ) {
            // Name, number and state come first; the avatar gets what they leave.
            val left = maxHeight - 150.dp * LocalDensity.current.fontScale
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AnimatedVisibility(!keys && left > 110.dp) {
                    CallerArt(call, caller, left.coerceIn(110.dp, 260.dp))
                }
                CallerFacts(call, caller)
                for ((id, label) in call.others) PlainButton(
                    label,
                    { actions.onSwitch(id) },
                    Modifier.padding(top = 12.dp),
                    Tone.TONAL,
                )
            }
        }
    }
    CardChoice(call, actions)
}

private enum class Controls {
    NONE,
    KEYS,
    BUTTONS,
}

@Composable
private fun CallerArt(call: CallView, caller: Caller, height: Dp) {
    val avatar = height * 0.45f
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Rings(call.ringing, height, avatar)
        AnimatedVisibility(
            !call.ringing,
            enter = fadeIn(Motion.arrive(500)),
            exit = fadeOut(Motion.leave()),
        ) {
            Line(
                when {
                    call.dialing -> Signal.CONNECTING
                    call.active -> Signal.VOICE
                    else -> Signal.OPEN
                },
                MaterialTheme.colorScheme.primary.copy(alpha = if (call.held) 0.35f else 0.8f),
                Modifier.fillMaxWidth().height(64.dp),
            )
        }
        Avatar(caller.name, caller.number, avatar)
    }
}

@Composable
private fun CallerFacts(call: CallView, caller: Caller) {
    Text(
        caller.name,
        Modifier.padding(horizontal = 24.dp),
        style = MaterialTheme.typography.headlineLarge,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    if (caller.facts.isNotEmpty())
        Text(
            caller.facts,
            Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    val active = call.active
    Text(
        when {
            call.ringing -> "来电"
            call.dialing -> "正在呼叫"
            call.held -> "已保持"
            else -> CallFlowPresentation.duration(call.seconds * 1000)
        },
        Modifier.padding(top = 10.dp)
            // A running clock must not be read out every second.
            .then(
                if (active) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            ),
        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TABULAR),
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Rings spread from the avatar while the phone rings, and are drawn back into it on answering. */
@Composable
private fun Rings(ringing: Boolean, height: Dp, avatar: Dp) {
    val spread by animateFloatAsState(if (ringing) 1f else 0f, Motion.move())
    val rings = if (ringing) ringPhase() else null
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(height)) {
        if (spread < 0.01f) return@Canvas
        val phase = rings?.value ?: 0f
        val inner = avatar.toPx() / 2
        val outer = size.height / 2
        for (ring in 0 until 3) {
            val along = (phase + ring / 3f) % 1f
            drawCircle(
                color,
                inner + (outer - inner) * along * spread,
                alpha = (1f - along) * 0.5f * spread,
                style = Stroke(2.dp.toPx()),
            )
        }
    }
}

@Composable
private fun ringPhase(): State<Float> =
    rememberInfiniteTransition()
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2_700, easing = LinearEasing)))

@Composable
private fun CallControls(call: CallView, actions: CallActions, onKeypad: () -> Unit) {
    var routing by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val route = Routes.firstOrNull { it.first == call.route }
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row {
            Control(
                R.drawable.ic_mic_off,
                "静音",
                { actions.mute(call.muted != true) },
                enabled = call.muted != null,
                lit = call.muted == true,
            )
            Control(R.drawable.ic_dialpad, "键盘", onKeypad, enabled = call.active)
            Control(
                route?.third ?: R.drawable.ic_volume_up,
                route?.second ?: "声音",
                { routing = true },
                enabled = route != null,
                lit = call.route == CallAudioState.ROUTE_SPEAKER,
            )
        }
        Row {
            Control(
                if (call.held) R.drawable.ic_play_arrow else R.drawable.ic_pause,
                if (call.held) "恢复" else "保持",
                { actions.hold(call.id) },
                enabled = call.holdable,
                lit = call.held,
            )
            Control(
                R.drawable.ic_call_merge,
                "合并",
                { merging = true },
                enabled = call.mergeable.isNotEmpty(),
            )
            Control(R.drawable.ic_more_vert, "更多", { more = true })
        }
    }
    Sheet(Unit.takeIf { routing }, "声音从哪里出", { routing = false }) {
        for ((value, label, icon) in Routes) if (call.routes and value != 0)
            SheetAction(icon, label) {
                routing = false
                actions.route(value)
            }
    }
    Sheet(Unit.takeIf { merging }, "和哪一通合并", { merging = false }) {
        for ((id, number) in call.mergeable) SheetAction(R.drawable.ic_call_merge, number) {
            merging = false
            actions.merge(call.id, id)
        }
    }
    Sheet(Unit.takeIf { more }, "更多", { more = false }) {
        SheetAction(R.drawable.ic_add, "再打一通") {
            more = false
            actions.open("CALLS")
        }
        SheetAction(R.drawable.ic_chat, "查看短信") {
            more = false
            actions.open("MESSAGES")
        }
    }
}

@Composable
private fun RowScope.Control(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    lit: Boolean = false,
) =
    Labelled(label, Modifier.weight(1f)) {
        val scheme = MaterialTheme.colorScheme
        GlassIconButton(
            icon,
            label,
            onClick,
            enabled = enabled,
            tint = if (lit) scheme.onSurface else Color.Unspecified,
            contentColor = if (lit) scheme.background else scheme.onSurface,
            size = 68.dp,
        )
    }

@Composable
private fun Labelled(label: String, modifier: Modifier = Modifier, button: @Composable () -> Unit) {
    Column(
        modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        button()
        // The button already says it to screen readers.
        Text(
            label,
            Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** The red button slides to the middle and becomes the one that hangs up. */
@Composable
private fun CallButtons(
    call: CallView,
    keys: Boolean,
    actions: CallActions,
    onHideKeys: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val middle by animateFloatAsState(if (call.ringing) 0f else 1f, Motion.move())
    var replying by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Labelled(
            if (call.ringing) "拒接" else "挂断",
            Modifier.align(BiasAlignment(-0.8f * (1f - middle), 0f)),
        ) {
            GlassIconButton(
                R.drawable.ic_call_end_filled,
                if (call.ringing) "拒接" else "挂断",
                { if (call.ringing) actions.reject(call.id) else actions.end(call.id) },
                tint = Color(0xFFD93A2F),
                contentColor = Color.White,
                size = 76.dp,
            )
        }
        Appearing(call.ringing && call.replies, Alignment.Center) {
            Labelled("短信回复") {
                GlassIconButton(
                    R.drawable.ic_chat,
                    "用短信回复并拒接",
                    { replying = true },
                    size = 56.dp,
                )
            }
        }
        Appearing(call.ringing, BiasAlignment(0.8f, 0f)) {
            Labelled("接听") {
                GlassIconButton(
                    R.drawable.ic_call_filled,
                    "接听",
                    { actions.answer(call.id) },
                    tint = scheme.primary,
                    contentColor = scheme.onPrimary,
                    size = 76.dp,
                )
            }
        }
        Appearing(keys, BiasAlignment(0.8f, 0f)) {
            Labelled("收起") {
                GlassIconButton(R.drawable.ic_expand_more, "收起键盘", onHideKeys, size = 56.dp)
            }
        }
    }
    Replies(replying, { replying = false }) { actions.reject(call.id, it) }
}

@Composable
private fun BoxScope.Appearing(
    visible: Boolean,
    alignment: Alignment,
    content: @Composable () -> Unit,
) =
    AnimatedVisibility(
        visible,
        Modifier.align(alignment),
        enter = fadeIn(Motion.arrive()) + scaleIn(Motion.move(), 0.7f),
        exit = fadeOut(Motion.leave()) + scaleOut(Motion.leave(), 0.7f),
    ) {
        content()
    }

@Composable
private fun Replies(open: Boolean, onDismiss: () -> Unit, onReply: (String) -> Unit) {
    val own = rememberTextFieldState()
    Sheet(Unit.takeIf { open }, "拒接并回复", onDismiss) {
        for (reply in listOf("现在不方便接听，稍后联系你。", "我正在忙，稍后回电。")) SheetAction(
            R.drawable.ic_chat,
            reply,
        ) {
            onDismiss()
            onReply(reply)
        }
        Column(Modifier.padding(horizontal = 12.dp).padding(top = 12.dp)) {
            Field(own, "自己写一条")
            PlainButton(
                "拒接并发送",
                {
                    onDismiss()
                    onReply(own.text.toString())
                },
                Modifier.padding(top = 12.dp).fillMaxWidth(),
                enabled = SMSPayloadPolicy.validBody(own.text.toString()),
            )
        }
    }
}

/** A tone sounds as long as its key is held. */
@Composable
private fun ToneKeys(call: CallView, actions: CallActions) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        for (line in Keys) Row(Modifier.width(300.dp)) {
            for (key in line) Key(
                key,
                Modifier.weight(1f)
                    .clip(ControlShape)
                    .semantics {
                        role = Role.Button
                        onClick {
                            scope.launch {
                                actions.startTone(call.id, key)
                                delay(180)
                                actions.stopTone(call.id)
                            }
                            true
                        }
                    }
                    .pointerInput(call.id) {
                        awaitEachGesture {
                            awaitFirstDown()
                            haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                            actions.startTone(call.id, key)
                            waitForUpOrCancellation()
                            actions.stopTone(call.id)
                        }
                    },
            )
        }
    }
}

/** Telecom waits for a card when the system has no default one. Leaving it open ends the call. */
@Composable
private fun CardChoice(call: CallView, actions: CallActions) {
    val context = LocalContext.current
    val asked = call.state == Call.STATE_SELECT_PHONE_ACCOUNT
    Sheet(Unit.takeIf { asked }, "用哪张卡拨打", { actions.end(call.id) }) {
        for (card in remember { DefaultCallAccount.snapshot(context).accounts() }) SheetAction(
            R.drawable.ic_sim_card,
            card.label(),
        ) {
            actions.choose(call.id, card)
        }
    }
}
