package moe.dov.telesim.phonecontrol

import android.Manifest
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import moe.dov.telesim.R

internal enum class SettingsGroup(val title: String) {
    SIM("SIM 卡名称和号码"),
    ROLES("默认应用和权限"),
    BACKGROUND("后台运行"),
    BRIDGE("音频桥"),
    AUDIO("音频兼容性"),
    DIAGNOSTICS("服务诊断"),
    ABOUT("关于"),
}

@Composable
internal fun SettingsPage() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    var choosingCard by remember { mutableStateOf(false) }
    val link = polled { StandaloneAgentService.linkStatus(context) }
    val card = polled { DefaultCallAccount.selectedLabel(context) }
    val roles = polled {
        listOfNotNull(
                "电话".takeIf { context.isDialer() },
                "短信".takeIf { DefaultSMSRole.held(context) },
            )
            .joinToString("、")
            .ifEmpty { "未设置" }
    }
    val calls = polled { context.granted(Manifest.permission.CALL_PHONE) }
    val background = polled { context.runsInBackground() }
    val bridge = polled {
        val manager = ShizukuBridgeManager.get(context)
        if (manager.privilegeConnected()) manager.activePrivilegeLabel() else "未连接"
    }
    val volume = polled { AppConfig.callAudioVolumeSelection(context) }
    val warning = MaterialTheme.palette.warning
    val normal = MaterialTheme.colorScheme.onSurfaceVariant

    Screen("设置") {
        fun open(group: SettingsGroup) = { navigator.open(Route.Settings(group)) }
        item {
            Group {
                Entry(
                    "Telegram 机器人",
                    { navigator.open(Route.Bind()) },
                    icon = R.drawable.ic_send,
                    detail = link.title(),
                )
            }
        }
        item {
            SectionTitle("电话与短信")
            Group {
                Entry(
                    "默认通话卡",
                    { choosingCard = true },
                    icon = R.drawable.ic_sim_card,
                    value = card,
                )
                Entry(
                    SettingsGroup.SIM.title,
                    open(SettingsGroup.SIM),
                    icon = R.drawable.ic_edit,
                )
                Entry(
                    SettingsGroup.ROLES.title,
                    open(SettingsGroup.ROLES),
                    icon = R.drawable.ic_apps,
                    value = if (calls) roles else "缺少权限",
                    valueColor = if (calls) normal else warning,
                )
            }
        }
        item {
            SectionTitle("通话声音与后台")
            Group {
                Entry(
                    SettingsGroup.BRIDGE.title,
                    open(SettingsGroup.BRIDGE),
                    icon = R.drawable.ic_graphic_eq,
                    value = bridge,
                )
                Entry(
                    SettingsGroup.AUDIO.title,
                    open(SettingsGroup.AUDIO),
                    icon = R.drawable.ic_hearing,
                    value = if (volume == "auto") "自动" else "自定义",
                )
                Entry(
                    SettingsGroup.BACKGROUND.title,
                    open(SettingsGroup.BACKGROUND),
                    icon = R.drawable.ic_bolt,
                    value = if (background) "已允许" else "未允许",
                    valueColor = if (background) normal else warning,
                )
            }
        }
        item {
            SectionTitle("更多")
            Group {
                Entry(
                    SettingsGroup.DIAGNOSTICS.title,
                    open(SettingsGroup.DIAGNOSTICS),
                    icon = R.drawable.ic_bug_report,
                )
                Entry(
                    SettingsGroup.ABOUT.title,
                    open(SettingsGroup.ABOUT),
                    icon = R.drawable.ic_info,
                    value = AppInformation.version(context),
                )
            }
        }
    }
    CallCardSheet(choosingCard) { choosingCard = false }
}
