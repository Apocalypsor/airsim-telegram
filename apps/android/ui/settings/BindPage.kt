package moe.dov.telesim.phonecontrol

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.function.Consumer
import org.json.JSONObject

@Composable
internal fun BindPage(route: Route.Bind) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val focus = LocalFocusManager.current
    var form by rememberSaveable { mutableStateOf(route.form) }
    val server = rememberTextFieldState(route.server)
    val code = rememberTextFieldState(TelegramPairing.displayCode(route.code))
    var message by rememberSaveable { mutableStateOf(route.problem) }
    var failed by rememberSaveable { mutableStateOf(route.problem.isNotEmpty()) }
    var busy by remember { mutableStateOf(TelegramBinder.running()) }
    var question by remember { mutableStateOf<Question?>(null) }
    val registration = remember(message, busy) { StandaloneAgentStore(context).registration() }

    fun fail(text: String) {
        message = text
        failed = true
    }
    fun submit() {
        if (TelegramBinder.callActive()) return fail("请在通话结束后再绑定")
        val origin =
            try {
                TelegramPairing.server(server.text.toString())
            } catch (invalid: IllegalArgumentException) {
                return fail(invalid.message.orEmpty())
            }
        val digits = TelegramPairing.code(code.text.toString())
        if (digits.isEmpty()) return fail("请输入 8 位配对码")
        focus.clearFocus()
        server.setTextAndPlaceCursorAtEnd(origin)
        message = ""
        busy = true
        TelegramBinder.bind(context, origin, digits)
    }
    fun unbind() {
        if (TelegramBinder.callActive()) return fail("请在通话结束后再解除绑定")
        question =
            Question(
                "解除绑定？",
                "解除后，Telegram 里不能再用这台手机接打电话、收发短信。服务器上的历史记录不会删除。",
                "解除绑定",
                danger = true,
            ) {
                message = ""
                busy = true
                TelegramBinder.unbind(context)
            }
    }

    DisposableEffect(Unit) {
        val listener =
            Consumer<TelegramBinder.Result> { result ->
                busy = false
                failed = !result.success()
                message = result.message()
                // After a wrong code or address the form stays as it was typed.
                if (result.success()) form = false
            }
        TelegramBinder.listen(listener)
        onDispose { TelegramBinder.unlisten(listener) }
    }
    UncoveredTouches()

    val editing = form || registration == null
    Screen(if (editing) "绑定 Telegram 机器人" else "管理绑定", onBack = navigator::back) {
        item {
            Column(
                Modifier.fillMaxWidth()
                    .clip(CardShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .animateContentSize(Motion.move())
                    .padding(20.dp)
            ) {
                val signal =
                    if (busy) Signal.CONNECTING else if (editing) Signal.BROKEN else Signal.OPEN
                val color by
                    animateColorAsState(
                        if (signal == Signal.OPEN) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                Connection(signal, color)
                if (message.isNotEmpty() || busy)
                    Text(
                        if (busy) "正在处理，请稍候…" else message,
                        Modifier.fillMaxWidth().padding(top = 16.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                        color =
                            if (failed && !busy) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium,
                    )
            }
        }
        if (editing) item { BindForm(server, code, busy, registration, ::submit) }
        else
            item {
                Binding(registration, busy, ::unbind) {
                    server.setTextAndPlaceCursorAtEnd(registration.optString("relay_url"))
                    code.setTextAndPlaceCursorAtEnd("")
                    message = ""
                    form = true
                }
            }
    }
    Ask(question) { question = null }
}

@Composable
private fun BindForm(
    server: TextFieldState,
    code: TextFieldState,
    busy: Boolean,
    registration: JSONObject?,
    onSubmit: () -> Unit,
) {
    Column(
        Modifier.padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Field(
            server,
            "服务器地址",
            hint = "sim.example.com",
            enabled = !busy,
            keyboard =
                KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
        )
        Field(
            code,
            "配对码",
            hint = "8 位数字",
            enabled = !busy,
            // The phone keypad is the numeric one that accepts the space of a pasted "1234 5678".
            keyboard =
                KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
            onDone = { onSubmit() },
            input =
                InputTransformation {
                    val shown = TelegramPairing.displayCode(asCharSequence())
                    if (!shown.contentEquals(asCharSequence())) replace(0, length, shown)
                },
            style =
                MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                ),
        )
        PlainButton("绑定", onSubmit, Modifier.fillMaxWidth(), enabled = !busy)
        Note(
            "配对码在 Telegram 机器人里获取，10 分钟内有效。绑定后，这个服务器可以用这台手机打电话、收发短信，" +
                "请确认地址是你自己的服务器。" +
                if (registration == null) "" else "\n\n现在绑定的是 ${describe(registration)}，绑定成功后会换成新的。"
        )
    }
}

@Composable
private fun Binding(
    registration: JSONObject,
    busy: Boolean,
    onUnbind: () -> Unit,
    onRebind: () -> Unit,
) {
    Column(
        Modifier.padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Group(lineStart = 16.dp) {
            Entry("机器人", null, value = "@" + registration.optString("bot_username"))
            Entry("服务器", null, value = registration.optString("relay_url"))
        }
        PlainButton("重新绑定", onRebind, Modifier.fillMaxWidth(), Tone.TONAL, !busy)
        PlainButton("解除绑定", onUnbind, Modifier.fillMaxWidth(), Tone.DANGER, !busy)
    }
}

private fun describe(registration: JSONObject) =
    "@${registration.optString("bot_username")}（${TelegramLinkStatus.host(registration)}）"

/** Another app drawing over this page must not be able to trick the user into binding. */
@Composable
private fun UncoveredTouches() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.filterTouchesWhenObscured = true
        onDispose { view.filterTouchesWhenObscured = false }
    }
}
