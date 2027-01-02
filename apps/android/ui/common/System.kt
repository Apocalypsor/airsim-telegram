package moe.dov.telesim.phonecontrol

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal fun Context.granted(permission: String) =
    checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

internal fun Context.isDialer(): Boolean =
    getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_DIALER)

internal fun Context.runsInBackground(): Boolean =
    getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

internal fun Context.copy(text: String) =
    getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("TeleSIM", text))

internal fun Context.appSettings() =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

/** Opens a page of another app; vendors leave some of the system's out. */
internal fun Context.open(page: Intent, overlays: Overlays, otherwise: String) {
    try {
        startActivity(page)
    } catch (_: ActivityNotFoundException) {
        overlays.notify(otherwise)
    } catch (_: SecurityException) {
        overlays.notify(otherwise)
    }
}

internal fun Activity.shareCrashReport(overlays: Overlays) =
    share(
        overlays,
        "TeleSIM Android 闪退报告",
        "发送闪退报告",
        CrashReportSharePayload.compose(CrashReportStore.read(filesDir), BridgeLog.read()),
    )

internal fun Activity.share(overlays: Overlays, subject: String, chooser: String, text: String) {
    try {
        DiagnosticExportProvider.share(this, subject, chooser, text)
    } catch (error: Exception) {
        BridgeLog.error("diagnostic_export_failed", error)
        overlays.notify("无法打开系统分享，日志仍保存在本机")
    }
}

/** Asks for a permission; the pages notice by themselves when it has been granted. */
@Composable
internal fun permissionRequest(permission: String): () -> Unit {
    val overlays = LocalOverlays.current
    val launcher =
        rememberLauncherForActivityResult(RequestPermission()) { granted ->
            if (!granted) overlays.notify("没有授权，可以在系统设置的应用权限里打开")
        }
    return { launcher.launch(permission) }
}

@Composable
internal fun dialerRequest(): () -> Unit {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val launcher =
        rememberLauncherForActivityResult(StartActivityForResult()) {
            if (!context.isDialer()) overlays.notify("没有更改默认电话应用")
        }
    return {
        val roles = context.getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_DIALER))
            launcher.launch(roles.createRequestRoleIntent(RoleManager.ROLE_DIALER))
        else overlays.notify("这台设备不支持更换默认电话应用")
    }
}

/**
 * A value of the agent, which reports no changes by itself: read again every [interval] while this
 * part of the screen is in front. Only the first time is on the main thread, unless [on] says so.
 */
@Composable
internal fun <T> polled(
    vararg keys: Any?,
    interval: Long = 1_000,
    on: CoroutineContext = Dispatchers.IO,
    read: () -> T,
): T {
    val value = remember(*keys) { mutableStateOf(read()) }
    Poll(value, *keys, interval = interval, on = on, read = read)
    return value.value
}

/** Like [polled], for what takes too long to wait for: null until it has been read. */
@Composable
internal fun <T> loaded(vararg keys: Any?, interval: Long = 1_000, read: () -> T): T? {
    val value = remember(*keys) { mutableStateOf<T?>(null) }
    Poll(value, *keys, interval = interval, on = Dispatchers.IO, read = read)
    return value.value
}

@Composable
private fun <T> Poll(
    value: MutableState<T>,
    vararg keys: Any?,
    interval: Long,
    on: CoroutineContext,
    read: () -> T,
) {
    val latest by rememberUpdatedState(read)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, *keys) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value.value = withContext(on) { latest() }
                delay(interval)
            }
        }
    }
}

/**
 * Rows of a system provider, read in the background whenever they change while the page is in
 * front. Null until the first read is done.
 */
@Composable
internal fun <T> provided(source: Uri, vararg keys: Any?, read: (Context) -> T): Result<T>? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var rows by remember(*keys) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(lifecycle, *keys) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            context.changes(source).collect {
                rows = withContext(Dispatchers.IO) { runCatching { read(context) } }
            }
        }
    }
    return rows
}

/** Emits once at the start and then for every change below [source]. */
private fun Context.changes(source: Uri) = callbackFlow {
    val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(self: Boolean) {
                trySend(Unit)
            }
        }
    trySend(Unit)
    try {
        contentResolver.registerContentObserver(source, true, observer)
    } catch (_: SecurityException) {
        // Without the permission there is nothing to observe; the page offers to ask for it.
    }
    awaitClose { contentResolver.unregisterContentObserver(observer) }
}
    .conflate()
