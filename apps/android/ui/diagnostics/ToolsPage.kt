package moe.dov.telesim.phonecontrol

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.dov.telesim.R

private val Filters = listOf("全部", "Agent", "SMS", "PCM", "Telecom")

@Composable
internal fun ToolsPage() {
    val activity = LocalActivity.current ?: return
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(Filters.first()) }
    val crashed = polled { CrashReportStore.hasReport(activity.filesDir) }
    val taps = polled { SmsConfirmationAccessibilityService.isEnabled(activity) }
    val listens = polled { SmsNotificationListenerService.isEnabled(activity) }
    val log =
        loaded(filter, interval = 2_000) {
                MainScreenPresentation.recentLogLines(BridgeLog.read(), filter, 60).lines()
            }
            .orEmpty()
    val save =
        rememberLauncherForActivityResult(CreateDocument("text/plain")) { file ->
            if (file != null)
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { activity.writeAudioReport(file) }
                    overlays.notify(if (saved) "音频检查记录已保存" else "没有保存成功，请再试一次")
                }
        }

    Screen("工具与日志", onBack = navigator::back) {
        if (crashed)
            item(key = "crash") {
                Group(color = MaterialTheme.colorScheme.errorContainer) {
                    Entry(
                        "分享上次的闪退报告",
                        { activity.shareCrashReport(overlays) },
                        icon = R.drawable.ic_error,
                        detail = "已脱敏，分享前不会离开这台手机",
                    )
                    Entry(
                        "删除报告",
                        {
                            CrashReportStore.clear(activity.filesDir)
                            overlays.notify("闪退报告已删除")
                        },
                        icon = R.drawable.ic_delete,
                    )
                }
            }
        item(key = "xiaomi") {
            SectionTitle("小米手机收发短信")
            Group {
                Entry(
                    "自动确认发送",
                    {
                        activity.open(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                            overlays,
                            "请在系统设置里搜索“无障碍”",
                        )
                    },
                    icon = R.drawable.ic_accessibility_new,
                    value = if (taps) "已开启" else "未开启",
                    detail = "只点系统的“是否发送短信”弹窗，不读取短信内容",
                )
                Entry(
                    "从通知接收短信",
                    {
                        activity.open(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                            overlays,
                            "请在系统设置里搜索“通知使用权”",
                        )
                    },
                    icon = R.drawable.ic_notifications,
                    value = if (listens) "已开启" else "未开启",
                    detail = "只转发系统短信应用的新短信通知",
                )
            }
        }
        item(key = "export") {
            SectionTitle("日志")
            Group {
                Entry(
                    "导出诊断",
                    { scope.export(activity, overlays) },
                    icon = R.drawable.ic_share,
                )
                Entry(
                    "保存音频检查记录",
                    { save.launch("TeleSIM-audio-watchdog-${System.currentTimeMillis()}.txt") },
                    icon = R.drawable.ic_save,
                )
                Entry(
                    "复制最近的日志",
                    {
                        activity.copy(DiagnosticExportFiles.clipboardText(BridgeLog.read()))
                        overlays.notify("日志已复制")
                    },
                    icon = R.drawable.ic_content_copy,
                )
                Entry("清空日志", BridgeLog::clear, icon = R.drawable.ic_delete)
            }
            Row(
                Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (name in Filters) FilterChip(
                    name == filter,
                    { filter = name },
                    { Text(name) },
                    shape = ControlShape,
                )
            }
        }
        items(log) { line -> LogLine(line) }
    }
}

@Composable
private fun LogLine(line: String) {
    SelectionContainer {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 7.dp)) {
            Text(
                MainScreenPresentation.activitySummary(line),
                style = MaterialTheme.typography.bodyMedium,
                color =
                    if (MainScreenPresentation.isErrorLog(line)) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                line,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun Context.writeAudioReport(file: Uri): Boolean =
    try {
        val report =
            AudioWatchdogReport.compose(
                AppInformation.version(this),
                Build.VERSION.SDK_INT,
                Build.MANUFACTURER,
                Build.MODEL,
                BridgeLog.read(),
            )
        contentResolver.openOutputStream(file, "wt")?.use { it.write(report.toByteArray()) } != null
    } catch (_: IOException) {
        false
    }
