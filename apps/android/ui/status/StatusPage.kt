package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import moe.dov.telesim.R

private enum class Detail(val title: String) {
    LINK("Telegram 连接"),
    AUDIO("音频桥"),
    PRIVILEGE("权限通道"),
}

private class Check(
    @DrawableRes val icon: Int,
    val name: String,
    val value: String,
    val fine: Boolean,
    val open: () -> Unit,
)

@Composable
internal fun StatusPage() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    var detail by rememberSaveable { mutableStateOf<Detail?>(null) }
    val link = polled { StandaloneAgentService.linkStatus(context) }
    val call = polled { CallFlowPresentation.latest(CallDiagnostics.snapshots()) }
    val uploads = polled { StandaloneAgentService.smsSummary() }
    val (attention, fine) = checks(navigator) { detail = it }.partition { !it.fine }

    Screen("TeleSIM") {
        item(key = "line") {
            LineCard(link, CallFlowPresentation.remote(call)) { detail = Detail.LINK }
        }
        if (attention.isNotEmpty()) {
            item(key = "attention") { Checks("需要处理", attention, Modifier.animateItem()) }
        }
        item(key = "fine") {
            Checks("运行情况", fine, Modifier.animateItem()) {
                if (uploads.result() != CloudSMSStatus.Result.NONE)
                    Entry("短信上传", null, icon = R.drawable.ic_send, value = uploads.description())
                val result = CallFlowPresentation.summary(call)
                Entry(
                    "通话诊断",
                    { navigator.open(Route.Diagnostics) },
                    icon = R.drawable.ic_troubleshoot,
                    value = result.compact(),
                    valueColor = result.state().color(),
                )
                Entry(
                    "工具与日志",
                    { navigator.open(Route.Tools) },
                    icon = R.drawable.ic_history,
                )
            }
        }
    }
    Sheet(detail, detail?.title.orEmpty(), { detail = null }) { shown ->
        SelectionContainer {
            Text(
                loaded(shown) { describe(context, shown) }.orEmpty(),
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun LineCard(link: TelegramLinkStatus, calling: Boolean, onDetail: () -> Unit) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val unbound = link.phase() == TelegramLinkStatus.Phase.UNBOUND
    val color by
        animateColorAsState(
            when (link.phase()) {
                TelegramLinkStatus.Phase.CONNECTED -> MaterialTheme.colorScheme.primary
                TelegramLinkStatus.Phase.CONNECTING -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.palette.warning
            }
        )
    fun bind() {
        // A phone that is still registered gets here when its binding was revoked.
        val server = StandaloneAgentStore(context).registration()?.optString("relay_url")
        navigator.open(Route.Bind(form = true, server.orEmpty()))
    }
    Column(
        Modifier.fillMaxWidth()
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable { if (unbound) bind() else onDetail() }
            .padding(20.dp)
    ) {
        Connection(
            when {
                calling -> Signal.VOICE
                link.phase() == TelegramLinkStatus.Phase.CONNECTED -> Signal.OPEN
                link.phase() == TelegramLinkStatus.Phase.CONNECTING -> Signal.CONNECTING
                else -> Signal.BROKEN
            },
            color,
        )
        AnimatedContent(
            if (calling) "通话中" to link.title() else link.title() to link.detail(),
            Modifier.padding(top = 18.dp).semantics { liveRegion = LiveRegionMode.Polite },
            transitionSpec = { fadeIn(Motion.arrive()) togetherWith fadeOut(Motion.leave()) },
        ) { (title, text) ->
            Column(Modifier.fillMaxWidth()) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Text(
                    text,
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (unbound || link.revoked())
            PlainButton(
                if (unbound) "绑定 Telegram 机器人" else "重新绑定",
                ::bind,
                Modifier.padding(top = 18.dp).fillMaxWidth(),
            )
    }
}

@Composable
private fun Checks(
    title: String,
    checks: List<Check>,
    modifier: Modifier,
    more: @Composable () -> Unit = {},
) {
    Column(modifier) {
        SectionTitle(title)
        Group {
            for (check in checks) Entry(
                check.name,
                check.open,
                icon = check.icon,
                iconTint =
                    if (check.fine) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.palette.warning,
                value = check.value,
                valueColor =
                    if (check.fine) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.palette.warning,
            )
            more()
        }
    }
}

@Composable
private fun checks(navigator: Navigator, show: (Detail) -> Unit): List<Check> {
    val context = LocalContext.current
    val bridge = ShizukuBridgeManager.get(context)
    val dialer = polled { context.isDialer() }
    val calls = polled { context.granted(Manifest.permission.CALL_PHONE) }
    val sends = polled { context.granted(Manifest.permission.SEND_SMS) }
    val receives = polled { context.granted(Manifest.permission.RECEIVE_SMS) }
    val background = polled { context.runsInBackground() }
    val running = polled {
        bridge.refreshBridgeStatus()
        bridge.bridgeRunning()
    }
    val privilege = polled {
        if (bridge.privilegeConnected()) bridge.activePrivilegeLabel() else ""
    }
    return listOf(
        Check(
            R.drawable.ic_call,
            "通话",
            if (!dialer) "未设为默认" else if (calls) "可用" else "缺少权限",
            dialer && calls,
        ) {
            if (dialer && calls) navigator.show(Tab.CALLS)
            else navigator.open(Route.Settings(SettingsGroup.ROLES))
        },
        Check(
            R.drawable.ic_chat_bubble,
            "短信",
            when {
                sends && receives -> "可用"
                receives -> "只能接收"
                sends -> "只能发送"
                else -> "缺少权限"
            },
            sends && receives,
        ) {
            navigator.show(Tab.MESSAGES)
        },
        Check(
            R.drawable.ic_shield,
            "权限通道",
            if (privilege.isEmpty()) "未连接" else "$privilege 已连接",
            privilege.isNotEmpty(),
        ) {
            if (privilege.isEmpty()) navigator.open(Route.Settings(SettingsGroup.BRIDGE))
            else show(Detail.PRIVILEGE)
        },
        Check(R.drawable.ic_graphic_eq, "音频桥", if (running) "运行中" else "未启动", running) {
            show(Detail.AUDIO)
        },
        Check(R.drawable.ic_bolt, "后台运行", if (background) "已允许" else "未允许", background) {
            navigator.open(Route.Settings(SettingsGroup.BACKGROUND))
        },
    )
}

private fun describe(context: Context, detail: Detail): String {
    val bridge = ShizukuBridgeManager.get(context)
    val (text, keywords) =
        when (detail) {
            Detail.LINK -> {
                val link = StandaloneAgentService.linkStatus(context)
                val store = StandaloneAgentStore(context)
                val heartbeat = store.lastHeartbeat()
                val server = store.registration()?.optString("relay_url")
                val seen =
                    if (heartbeat == 0L) "还没有" else DateFormat.format("MM-dd HH:mm:ss", heartbeat)
                "${link.title()}\n${link.detail()}" +
                    (if (server == null) "" else "\n服务器：$server\n最近心跳：$seen") to
                    arrayOf("standalone", "telegram")
            }
            Detail.AUDIO ->
                "权限通道：${bridge.status()}\n" +
                    when {
                        !bridge.privilegeConnected() -> "权限通道还没有连接，音频桥不能启动。"
                        !bridge.bridgeRunning() -> "音频桥还没有启动。"
                        else -> "音频桥正在运行。双向声音要实际打一通电话才能确认。"
                    } to arrayOf("pcm", "shizuku")
            Detail.PRIVILEGE ->
                "${bridge.status()}\nRoot 和 Shizuku 有一个连上就行。" to arrayOf("shizuku", "local_output")
        }
    val log = MainScreenPresentation.recentMatchingLogLines(BridgeLog.read(), 12, *keywords)
    return "$text\n\n相关日志（新到旧）\n$log"
}
