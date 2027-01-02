package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.delete
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import moe.dov.telesim.R

internal val Keys = listOf("123", "456", "789", "*0#")
private val Letters =
    mapOf(
        '2' to "ABC",
        '3' to "DEF",
        '4' to "GHI",
        '5' to "JKL",
        '6' to "MNO",
        '7' to "PQRS",
        '8' to "TUV",
        '9' to "WXYZ",
        '0' to "+",
    )

/** Places a call and follows it until Telecom reports it, without ever repeating the attempt. */
@Stable
internal class Dialer(
    private val context: Context,
    private val overlays: Overlays,
    private val askForRole: () -> Unit,
    val number: TextFieldState,
) {
    private val feedback = LocalDialFeedback()
    private var observation: CallRepository.OutgoingCallObservation? = null
    private var callID = ""
    private var opened = false

    fun submit() {
        val value = number.text.trim().toString()
        if (value.isEmpty()) return overlays.notify("请输入号码")
        if (!context.isDialer()) {
            overlays.notify("设为默认电话应用后才能拨打")
            return askForRole()
        }
        if (!feedback.begin(SystemClock.elapsedRealtime())) return
        close()
        callID = ""
        opened = false
        observation = CallRepository.observeOutgoing(value)
        try {
            context
                .getSystemService(TelecomManager::class.java)
                .placeCall(
                    Uri.fromParts("tel", value, null),
                    DefaultCallAccount.dialExtras(context),
                )
        } catch (error: RuntimeException) {
            feedback.rejected()
            close()
            overlays.notify(error.message ?: "系统没有接受这次拨号")
        }
    }

    /** Called while the page is in front. Opens the call screen once per call. */
    fun progress(): Progress {
        if (callID.isEmpty()) callID = observation?.matchingCallID().orEmpty()
        val state = if (callID.isEmpty()) -1 else CallRepository.state(callID)
        if (!opened && state != -1 && state != Call.STATE_DISCONNECTED) {
            opened = true
            context.showCall(callID)
        }
        feedback.update(
            SystemClock.elapsedRealtime(),
            state != -1,
            TelecomStateMapper.toWireState(state),
        )
        if (!feedback.busy()) close()
        return Progress(feedback.label(), feedback.busy(), feedback.animating())
    }

    fun close() {
        observation?.close()
        observation = null
    }

    data class Progress(val label: String, val busy: Boolean, val waiting: Boolean)
}

@Composable
internal fun rememberDialer(number: TextFieldState): Dialer {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val askForRole = dialerRequest()
    // A call dialled here opens its screen only while the user stays.
    val dialer = remember(LocalOnTop.current) { Dialer(context, overlays, askForRole, number) }
    DisposableEffect(dialer) { onDispose { dialer.close() } }
    return dialer
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Keypad(open: Boolean, onDismiss: () -> Unit, dialer: Dialer) {
    val progress = polled(interval = 500, on = Dispatchers.Main) { dialer.progress() }
    var choosing by remember { mutableStateOf(false) }
    Sheet(Unit.takeIf { open }, "拨号", onDismiss) {
        Display(dialer.number)
        DialKeys(
            onKey = { dialer.number.edit { replace(selection.min, selection.max, it.toString()) } },
            onHold = {
                if (it == '0') dialer.number.edit { replace(selection.min, selection.max, "+") }
            },
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val context = LocalContext.current
            val card = polled { DefaultCallAccount.selectedLabel(context) }
            PlainButton(
                card,
                { choosing = true },
                Modifier.weight(1f),
                Tone.TONAL,
                icon = R.drawable.ic_sim_card,
            )
            PlainButton(
                if (progress.waiting) "正在拨号…" else if (progress.busy) "通话中" else "拨打",
                dialer::submit,
                Modifier.weight(1f),
                enabled = !progress.busy,
                icon = R.drawable.ic_call_filled,
            )
        }
        AnimatedVisibility(progress.label.isNotEmpty()) {
            Row(
                Modifier.padding(start = 12.dp, top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (progress.waiting) LoadingIndicator(Modifier.size(28.dp))
                Text(
                    progress.label,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    CallCardSheet(choosing) { choosing = false }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Display(number: TextFieldState) {
    val size = if (number.text.length <= 9) 38 else if (number.text.length <= 13) 30 else 23
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.height(72.dp), verticalAlignment = Alignment.CenterVertically) {
        // The keypad below replaces the keyboard; pasting and moving the cursor still work.
        InterceptPlatformTextInput({ _, _ -> awaitCancellation() }) {
            BasicTextField(
                number,
                Modifier.weight(1f).padding(start = 48.dp).semantics { contentDescription = "号码" },
                textStyle =
                    MaterialTheme.typography.displaySmall.copy(
                        color = scheme.onSurface,
                        fontSize = size.sp,
                        textAlign = TextAlign.Center,
                    ),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(scheme.primary),
                decorator = { field ->
                    Box(contentAlignment = Alignment.Center) {
                        if (number.text.isEmpty())
                            Text(
                                "输入号码",
                                style = MaterialTheme.typography.titleLarge,
                                color = scheme.onSurfaceVariant,
                            )
                        field()
                    }
                },
            )
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (number.text.isNotEmpty())
                Icon(
                    painterResource(R.drawable.ic_backspace),
                    "删除，长按清空",
                    Modifier.clip(ControlShape)
                        .combinedClickable(
                            role = Role.Button,
                            onLongClick = { number.clearText() },
                            onClick = {
                                number.edit {
                                    if (selection.collapsed && selection.min > 0)
                                        delete(selection.min - 1, selection.min)
                                    else delete(selection.min, selection.max)
                                }
                            },
                        )
                        .padding(12.dp),
                )
        }
    }
}

@Composable
internal fun DialKeys(onKey: (Char) -> Unit, onHold: (Char) -> Unit) {
    val haptics = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (line in Keys) Row {
            for (key in line) Key(
                key,
                Modifier.weight(1f).clip(ControlShape).combinedClickable(
                    role = Role.Button,
                    onLongClick = { onHold(key) }.takeIf { key == '0' },
                ) {
                    haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                    onKey(key)
                },
            )
        }
    }
}

/** A digit with its letters. What happens on a touch is up to [modifier]. */
@Composable
internal fun Key(key: Char, modifier: Modifier) {
    Column(
        modifier.heightIn(min = 62.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(key.toString(), style = MaterialTheme.typography.headlineMedium)
        Letters[key]?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Chooses the card for calls from this phone and from Telegram. */
@Composable
internal fun CallCardSheet(open: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val askForState = permissionRequest(Manifest.permission.READ_PHONE_STATE)
    Sheet(Unit.takeIf { open }, "默认通话卡", onDismiss) {
        val cards = polled { DefaultCallAccount.snapshot(context) }
        val chosen = DefaultCallAccount.selectedKey(context)
        SheetChoice("跟随系统默认", "", chosen.isEmpty()) {
            DefaultCallAccount.followSystem(context)
            onDismiss()
        }
        for (card in cards.accounts()) SheetChoice(
            card.label(),
            card.number(),
            card.key() == chosen,
        ) {
            DefaultCallAccount.select(context, card)
            onDismiss()
        }
        if (cards.error().isNotEmpty()) Note(cards.error())
        if (!context.granted(Manifest.permission.READ_PHONE_STATE))
            SheetAction(R.drawable.ic_shield, "允许读取通话卡", onClick = askForState)
    }
}
