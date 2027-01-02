package moe.dov.telesim.phonecontrol

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Asks for what the app needs, one thing after another. Each step waits until the user is on a page
 * where a question does not interrupt them, and a refusal never stops the steps after it.
 */
internal class Setup(
    private val activity: ComponentActivity,
    private val navigator: Navigator,
    private val overlays: Overlays,
    shizukuChecked: Boolean,
) {
    private val shizukuPolicy = ShizukuStartupPolicy(shizukuChecked)
    private val permissions = Request(activity, RequestMultiplePermissions())
    private val pages = Request(activity, StartActivityForResult())
    private val bridge = ShizukuBridgeManager.get(activity)

    var question by mutableStateOf<Question?>(null)
    val shizukuChecked: Boolean
        get() = shizukuPolicy.checked()

    suspend fun run() {
        undisturbed()
        val missing = missingPermissions()
        if (missing.isNotEmpty()) permissions.answer(missing)
        undisturbed()
        askForInbox()
        undisturbed()
        val authorize = askForShizuku()
        undisturbed()
        becomeDialer(authorize)
        StandaloneAgentService.start(activity)
        undisturbed()
        offerCrashReport()
    }

    fun scanInbox() {
        if (!activity.granted(Manifest.permission.READ_SMS)) return
        val app = activity.applicationContext
        activity.lifecycleScope.launch(InboxScan) { SMSInboxScanner.scanIfDue(app) }
    }

    private suspend fun undisturbed() {
        activity.lifecycle.currentStateFlow
            .combine(snapshotFlow { navigator.undisturbed }) { state, free ->
                state.isAtLeast(Lifecycle.State.RESUMED) && free
            }
            .first { it }
    }

    private fun missingPermissions() =
        RuntimePermissionPolicy.missingPermissions(
            Build.VERSION.SDK_INT,
            activity.granted(Manifest.permission.CALL_PHONE),
            activity.granted(Manifest.permission.SEND_SMS),
            activity.granted(Manifest.permission.RECEIVE_SMS),
            activity.granted(Manifest.permission.READ_PHONE_STATE),
            activity.granted(Manifest.permission.READ_PHONE_NUMBERS),
            activity.granted(Manifest.permission.POST_NOTIFICATIONS),
        )

    private suspend fun askForInbox() {
        val asked = activity.getPreferences(Context.MODE_PRIVATE)
        val missing =
            RuntimePermissionPolicy.optionalInboxPermissions(
                activity.granted(Manifest.permission.READ_SMS),
                asked.getBoolean(INBOX_ASKED, false),
            )
        if (missing.isEmpty()) return
        asked.edit().putBoolean(INBOX_ASKED, true).apply()
        permissions.answer(missing)
        scanInbox()
    }

    /** Returns whether the user wants to authorize this app in Shizuku. */
    private suspend fun askForShizuku(): Boolean {
        val now = bridge.startupSnapshot()
        val prompt: ShizukuStartupPolicy.Prompt =
            shizukuPolicy.inspect(now.installed(), now.running(), now.authorized(), true)
        when (prompt) {
            ShizukuStartupPolicy.Prompt.INSTALL -> {
                val wanted =
                    ask(
                        "需要安装 Shizuku",
                        "通话声音要靠 Shizuku 传到 Telegram，这台手机还没有安装。装好后启动它的服务，再授权 TeleSIM。\n\n" +
                            "官方下载：\n${ShizukuBridgeManager.DOWNLOAD_URL}",
                        "下载 Shizuku",
                    )
                if (wanted)
                    visit(Intent(Intent.ACTION_VIEW, Uri.parse(ShizukuBridgeManager.DOWNLOAD_URL)))
            }
            ShizukuStartupPolicy.Prompt.START -> {
                val wanted =
                    ask(
                        "Shizuku 尚未运行",
                        "Shizuku 已安装，但服务没有启动，通话声音传不到 Telegram。请打开 Shizuku，用无线调试或 Root 启动服务，再回到这里。",
                        "打开 Shizuku",
                    )
                if (wanted)
                    visit(
                        activity.packageManager.getLaunchIntentForPackage(
                            ShizukuBridgeManager.MANAGER_PACKAGE
                        )
                    )
            }
            ShizukuStartupPolicy.Prompt.AUTHORIZE ->
                return ask(
                    "需要 Shizuku 授权",
                    "请允许 TeleSIM 使用 Shizuku，通话声音才能传到 Telegram。\n\n" +
                        "以前拒绝过的话，请在 Shizuku 的“已授权应用”里允许 TeleSIM。",
                    "授权",
                )
            ShizukuStartupPolicy.Prompt.NONE -> {}
        }
        return false
    }

    private suspend fun visit(page: Intent?) {
        try {
            // Without NEW_TASK the user comes back to this activity, which then goes on.
            page?.let { pages.answer(it.setFlags(0)) } ?: overlays.notify("无法打开 Shizuku，请从官方下载页安装")
        } catch (error: ActivityNotFoundException) {
            BridgeLog.error("shizuku_startup_action_failed", error)
            overlays.notify("没有可以打开下载页的浏览器")
        }
    }

    private suspend fun becomeDialer(authorize: Boolean) {
        var mayAsk = authorize
        var next: DialerRoleSetupPolicy.Action =
            if (authorize) DialerRoleSetupPolicy.Action.SHIZUKU
            else
                DialerRoleSetupPolicy.initial(
                    activity.isDialer(),
                    bridge.dialerRoleAutomationAuthorized(),
                )
        while (true) {
            next =
                when (next) {
                    DialerRoleSetupPolicy.Action.COMPLETE -> return
                    DialerRoleSetupPolicy.Action.SHIZUKU -> {
                        val granted = grantedByShizuku(mayAsk) && activity.isDialer()
                        DialerRoleSetupPolicy.afterPrivilegedAttempt(granted)
                    }
                    DialerRoleSetupPolicy.Action.SYSTEM_ROLE -> {
                        askForDialerRole()
                        mayAsk = true
                        DialerRoleSetupPolicy.afterSystemRequest(
                            activity.isDialer(),
                            bridge.dialerRoleAutomationAvailable(),
                        )
                    }
                    DialerRoleSetupPolicy.Action.SETTINGS -> {
                        pages.answer(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                        if (!activity.isDialer()) overlays.notify("还不是默认电话应用，可以在设置里再改")
                        return
                    }
                }
        }
    }

    private suspend fun askForDialerRole() {
        val roles = activity.getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_DIALER))
            pages.answer(roles.createRequestRoleIntent(RoleManager.ROLE_DIALER))
        else overlays.notify("这台设备不支持更换默认电话应用")
    }

    private suspend fun grantedByShizuku(mayAsk: Boolean): Boolean =
        suspendCancellableCoroutine { waiting ->
            bridge.ensureDialerRole(mayAsk) { success, detail ->
                if (!success) overlays.notify("$detail，请在默认应用中选择 TeleSIM")
                if (waiting.isActive) waiting.resume(success)
            }
        }

    private suspend fun offerCrashReport() {
        if (crashReportOffered || !CrashReportStore.hasReport(activity.filesDir)) return
        crashReportOffered = true
        val share =
            ask(
                "检测到上次闪退",
                "脱敏后的报告保存在这台手机上，不会自动上传。现在分享吗？",
                "分享",
                "查看" to { navigator.open(Route.Tools) },
            )
        if (share) activity.shareCrashReport(overlays)
    }

    private suspend fun ask(
        title: String,
        text: String,
        confirm: String,
        other: Pair<String, () -> Unit>? = null,
    ): Boolean = suspendCancellableCoroutine { waiting ->
        fun answer(value: Boolean) {
            if (waiting.isActive) waiting.resume(value)
        }
        question =
            Question(
                title,
                text,
                confirm,
                cancel = "稍后",
                other =
                    other?.let { (label, action) ->
                        label to
                            {
                                action()
                                answer(false)
                            }
                    },
                onCancel = { answer(false) },
                onConfirm = { answer(true) },
            )
    }

    /** An activity result as the value of a call. */
    private class Request<I, O>(
        activity: ComponentActivity,
        contract: ActivityResultContract<I, O>,
    ) {
        private var waiting = CompletableDeferred<O>()
        private val launcher = activity.registerForActivityResult(contract) { waiting.complete(it) }

        suspend fun answer(input: I): O {
            waiting = CompletableDeferred()
            launcher.launch(input)
            return waiting.await()
        }
    }

    private companion object {
        const val INBOX_ASKED = "optional_sms_prompted"
        val InboxScan = Dispatchers.IO.limitedParallelism(1)

        /** Once per process is enough; the report stays available on the tools page. */
        var crashReportOffered = false
    }
}
