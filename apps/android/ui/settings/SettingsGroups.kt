package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.dov.telesim.R

@Composable
internal fun SettingsGroupPage(group: SettingsGroup) {
    val navigator = LocalNavigator.current
    Screen(group.title, onBack = navigator::back) {
        item {
            when (group) {
                SettingsGroup.SIM -> SimCards()
                SettingsGroup.ROLES -> Roles()
                SettingsGroup.BACKGROUND -> Background()
                SettingsGroup.BRIDGE -> Bridge()
                SettingsGroup.AUDIO -> AudioCompatibility()
                SettingsGroup.DIAGNOSTICS -> ServiceDiagnostics()
                SettingsGroup.ABOUT -> About()
            }
        }
    }
}

@Composable
private fun SimCards() {
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val cards = polled { DefaultCallAccount.snapshot(context) }
    Column {
        if (cards.accounts().isEmpty()) {
            Note(cards.error().ifEmpty { "没有已启用的 SIM 卡" })
            return@Column
        }
        Group {
            for (card in cards.accounts()) Entry(
                card.label(),
                { editing = card.key() },
                icon = R.drawable.ic_sim_card,
                detail = card.number().ifEmpty { "没有号码" },
            )
        }
        Note("名称和号码跟着卡走，换卡槽不变，换上别的卡也不会沿用。只改显示，不影响打电话和发短信。")
    }
    // What the carrier provides, as the hints of the form.
    val system = editing?.let { key ->
        DefaultCallAccount.systemSnapshot(context).accounts().firstOrNull { it.key() == key }
    }
    Dialog(system, system?.label().orEmpty(), { editing = null }) { card ->
        SimForm(card) { editing = null }
    }
}

@Composable
private fun SimForm(card: DefaultCallAccount.Account, onDone: () -> Unit) {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val custom = remember(card.key()) { CustomSIM.of(context, card.key()) }
    val name = rememberTextFieldState(custom.name())
    val number = rememberTextFieldState(custom.number())
    var problem by remember { mutableStateOf("") }
    Column(
        Modifier.padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Field(
            name,
            "SIM 卡名称",
            hint = card.carrierName().ifEmpty { card.label() },
            input = InputTransformation.maxLengthTrim(CustomSIM.MAX_NAME_LENGTH),
        )
        Field(
            number,
            "SIM 卡号码",
            hint = card.number().ifEmpty { "+12125550100" },
            problem = problem,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        Note("留空就用运营商提供的。")
    }
    DialogActions(
        "保存",
        onConfirm = {
            val cleaned = CustomSIM.cleanNumber(number.text.toString())
            if (cleaned == null) problem = "请填 3 到 20 位数字，可以用 + 开头"
            else {
                val named = CustomSIM(name.text.trim().toString(), cleaned)
                DefaultCallAccount.customize(context, card.key(), named)
                StandaloneAgentService.reportSIMs()
                overlays.notify("已保存")
                onDone()
            }
        },
        onCancel = onDone,
    )
}

@Composable
private fun Roles() {
    val activity = LocalActivity.current ?: return
    val overlays = LocalOverlays.current
    val dialer = polled { activity.isDialer() }
    val messages = polled { DefaultSMSRole.held(activity) }
    val calls = polled { activity.granted(Manifest.permission.CALL_PHONE) }
    val inbox = polled { activity.granted(Manifest.permission.READ_SMS) }
    val askForRole = dialerRequest()
    Column {
        Group {
            Entry(
                "默认电话应用",
                askForRole.takeIf { !dialer },
                icon = R.drawable.ic_call,
                value = if (dialer) "已设为 TeleSIM" else "设置",
            )
            Entry(
                "默认短信应用",
                { DefaultSMSRole.request(activity) }.takeIf { !messages },
                icon = R.drawable.ic_chat_bubble,
                value = if (messages) "已设为 TeleSIM" else "设置",
            )
            Entry(
                "系统的默认应用设置",
                {
                    activity.open(
                        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                        overlays,
                        "请在系统设置里管理默认应用",
                    )
                },
                icon = R.drawable.ic_apps,
            )
        }
        Note("设为默认电话应用后，才能从 Telegram 接打电话。设为默认短信应用后，可以发彩信、删除短信，彩信可能产生运营商费用。")
        SectionTitle("权限")
        Group {
            Entry(
                "拨打电话",
                { activity.startActivity(activity.appSettings()) },
                icon = R.drawable.ic_shield,
                value = if (calls) "已允许" else "未允许",
            )
            Entry(
                "读取短信",
                { activity.startActivity(activity.appSettings()) },
                icon = R.drawable.ic_shield,
                value = if (inbox) "已允许" else "未允许",
            )
        }
        Note("读取短信是可选的：系统漏掉通知时，用它补取新收到的短信，不会导入以前的短信。")
    }
}

@Composable
private fun Background() {
    val context = LocalContext.current
    val allowed = polled { context.runsInBackground() }
    Column {
        Group {
            Entry(
                "在后台保持运行",
                null,
                icon = R.drawable.ic_bolt,
                value = if (allowed) "已允许" else "未允许",
                valueColor =
                    if (allowed) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.palette.warning,
            )
        }
        Note("每 15 分钟检查一次，后台服务被系统关掉就重新启动。" + if (allowed) "" else "没有允许时，系统可能拦下重启，这时会发通知提醒你。")
        if (!allowed)
            PlainButton(
                "允许后台运行",
                {
                    val self = Uri.parse("package:${context.packageName}")
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self)
                        )
                    } catch (_: ActivityNotFoundException) {
                        context.startActivity(context.appSettings())
                    }
                },
                Modifier.padding(top = 16.dp).fillMaxWidth(),
            )
    }
}

@Composable
private fun Bridge() {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val bridge = ShizukuBridgeManager.get(context)
    val status = polled {
        bridge.refreshBridgeStatus()
        bridge.status()
    }
    val channel = polled { PrivilegeChannelPreference.get(context) }
    Column {
        Group { Entry("现在的状态", null, icon = R.drawable.ic_graphic_eq, detail = status) }
        Note("通话声音要通过 Shizuku 或 KernelSU Root 传到 Telegram，两个有一个就行。")
        SectionTitle("使用哪个通道")
        Group(lineStart = 52.dp) {
            for (choice in PrivilegeChannelPreference.Channel.entries) ChoiceEntry(
                PrivilegeChannelPreference.label(choice),
                choice == channel,
                {
                    if (choice != channel) {
                        bridge.setPrivilegeChannel(choice)
                        overlays.notify("已切换，正在重新启动音频桥")
                    }
                },
            )
        }
        SectionTitle("重新连接")
        Group {
            Entry(
                "授权 Shizuku 并启动",
                bridge::requestPermission,
                icon = R.drawable.ic_play_arrow,
            )
            Entry("打开 Shizuku", bridge::openShizuku, icon = R.drawable.ic_open_in_new)
            Entry(
                "请求 Root 授权",
                {
                    bridge.requestRootPermission()
                    overlays.notify("正在请求 Root 授权")
                },
                icon = R.drawable.ic_shield,
            )
        }
    }
}

@Composable
private fun AudioCompatibility() {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val bridge = ShizukuBridgeManager.get(context)
    var version by remember { mutableIntStateOf(0) }
    val volume = remember(version) { AppConfig.callAudioVolumeSelection(context) }
    val preserves =
        remember(version) { AppConfig.callAudioVolumePolicy(context) == "preserve_volume" }
    val handsfree = remember(version) { AppConfig.virtualHandsfree(context) }
    val mixed =
        remember(version) { AppConfig.handsfreeRoute(context) == HandsfreeHello.Route.MIXED }
    var probe by rememberSaveable { mutableStateOf("") }
    var probing by remember { mutableStateOf(false) }

    fun change(during: Boolean = false, message: String, apply: () -> Unit) {
        if (!during && CallRepository.callIDs().isNotEmpty()) return overlays.notify("请在通话结束后再切换")
        apply()
        version++
        bridge.refreshCallAudioVolumePolicy()
        TeleSIMInCallService.refreshAudioPolicy()
        overlays.notify(message)
    }

    Column {
        SectionTitle("通话时手机的音量")
        Group(lineStart = 52.dp) {
            for ((key, title, detail) in
                listOf(
                    Triple("auto", "自动", "Pixel 6 保留通话音量，其他手机调到最低"),
                    Triple("preserve", "保留通话音量", "Telegram 里声音太小时选这个"),
                    Triple("minimum", "调到最低", "减少手机自己出声，挂断后恢复"),
                )) ChoiceEntry(
                title,
                key == volume,
                {
                    if (key != volume)
                        change(during = true, "已保存，正在应用") {
                            AppConfig.setCallAudioVolumeSelection(context, key)
                        }
                },
                enabled = !mixed,
                detail = detail,
            )
        }
        Note(
            when {
                mixed -> "兼容上行开着时不使用这项设置。"
                preserves -> "现在保留通话音量：可以用音量键调整，手机可能会出声。"
                else -> "现在会调到最低音量，但不能保证完全没有声音。"
            }
        )
        if (Build.VERSION.SDK_INT < 33) return@Column

        SectionTitle("实验功能")
        Group(lineStart = 16.dp) {
            SwitchEntry(
                "虚拟免提",
                handsfree,
                { on ->
                    change(message = if (on) "下次通话会尝试虚拟免提" else "已关闭虚拟免提") {
                        AppConfig.virtualHandsfree(context, on)
                    }
                },
                detail = "让系统直接把通话声音交给 TeleSIM。需要机型支持，启动不成功时用原来的方式。",
            )
            if (AppConfig.supportsMixedUplink(context))
                SwitchEntry(
                    "兼容上行",
                    mixed,
                    { on ->
                        change(message = if (on) "下次通话会尝试兼容上行" else "已关闭兼容上行") {
                            AppConfig.mixedUplink(context, on)
                        }
                    },
                    enabled = handsfree,
                    detail = "配合虚拟免提使用。有的手机会出声，或者只有一边有声音，出现时请挂断并关闭。",
                )
        }
        PlainButton(
            if (probing) "正在检测…" else "检测是否支持虚拟免提",
            {
                probing = true
                scope.launch {
                    probe = withContext(Dispatchers.IO) { bridge.probeHandsfree() }
                    probing = false
                }
            },
            Modifier.padding(top = 16.dp).fillMaxWidth(),
            Tone.TONAL,
            enabled = !probing,
        )
        if (probe.isNotEmpty()) Note(probe)
    }
}

@Composable
private fun ServiceDiagnostics() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf("") }
    var verbose by remember { mutableStateOf(AppConfig.debugEnabled(context)) }
    Column {
        Group {
            Entry(
                "通话诊断",
                { navigator.open(Route.Diagnostics) },
                icon = R.drawable.ic_troubleshoot,
            )
            Entry("工具与日志", { navigator.open(Route.Tools) }, icon = R.drawable.ic_history)
        }
        SectionTitle("记录")
        Group {
            SwitchEntry(
                "详细日志",
                verbose,
                {
                    verbose = it
                    BridgeLog.setDebugEnabled(context, it)
                },
                detail = "排查问题时打开，日志只保存在这台手机上。",
            )
        }
        SectionTitle("服务器")
        PlainButton(
            if (checking) "正在检查…" else "检查服务器连接",
            {
                checking = true
                scope.launch {
                    result = withContext(Dispatchers.IO) { heartbeat() }
                    checking = false
                }
            },
            Modifier.fillMaxWidth(),
            Tone.TONAL,
            enabled = !checking,
        )
        Note(result.ifEmpty { "只检查绑定和连接，不会拨号或发短信。" })
    }
}

private fun heartbeat(): String =
    try {
        StandaloneAgentService.sendManualHeartbeat()
        "服务器已收到。通话声音要实际打一通电话才能确认。"
    } catch (error: Exception) {
        BridgeLog.error("manual_heartbeat_failed", error)
        "连接失败：" +
            if (error is IOException) TelegramPairing.failure(error)
            else DebugRedactor.sanitize(error.message.toString())
    }

@Composable
private fun About() {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    var license by rememberSaveable { mutableStateOf(false) }
    fun browse(url: String) = {
        context.open(Intent(Intent.ACTION_VIEW, Uri.parse(url)), overlays, "没有可以打开网页的浏览器")
    }
    Column {
        Group {
            Entry(
                "TeleSIM",
                null,
                icon = R.drawable.ic_info,
                value = AppInformation.version(context),
            )
            Entry(
                "GitHub 仓库",
                browse(AppInformation.REPOSITORY_URL),
                icon = R.drawable.ic_open_in_new,
            )
            Entry(
                "版本发布与下载",
                browse(AppInformation.RELEASES_URL),
                icon = R.drawable.ic_download,
            )
        }
        Note("AirSIM 的非官方修改版，与 AirSIM 项目无关联，仅限非商业使用。")
        SectionTitle("致谢")
        Group(lineStart = 16.dp) {
            // Icons8 asks for a visible link in return for the launcher icon.
            Entry("图标来自 Icons8", browse("https://icons8.com"))
            Entry("彩信组件开源许可", { license = true })
        }
    }
    Sheet(Unit.takeIf { license }, "Apache License 2.0", { license = false }) {
        val text = remember {
            context.resources.openRawResource(R.raw.aosp_mms_license).bufferedReader().readText()
        }
        SelectionContainer {
            Text(
                text,
                Modifier.padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
