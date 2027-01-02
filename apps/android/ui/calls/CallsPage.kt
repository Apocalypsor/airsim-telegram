package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import android.provider.CallLog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.dov.telesim.R

/** @param name from the contacts, or the number itself */
private data class Recent(val call: LocalPhoneData.Recent, val name: String) {
    val number = call.number().orEmpty()
}

@Composable
internal fun CallsPage() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val dialer = rememberDialer(navigator.number)
    val search = rememberTextFieldState()
    var missedOnly by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Recent?>(null) }
    val allowed = polled { context.granted(Manifest.permission.READ_CALL_LOG) }
    val askForLog = permissionRequest(Manifest.permission.READ_CALL_LOG)
    val recents =
        provided(CallLog.Calls.CONTENT_URI, allowed) { app ->
            LocalPhoneData.recents(app).map { Recent(it, LocalContacts.name(app, it.number())) }
        }
    val current = polled { CallRepository.firstId() }

    Screen(
        "通话",
        actions = {
            GlassIconButton(
                R.drawable.ic_contacts,
                "联系人",
                { navigator.open(Route.Contacts()) },
            )
        },
        floating = {
            GlassIconButton(
                R.drawable.ic_dialpad_filled,
                "拨号盘",
                { navigator.keypad = true },
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = contentEdge())
                    .padding(bottom = bottomEdge() + LocalBottomSpace.current + 16.dp),
                tint = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                size = 60.dp,
            )
        },
    ) {
        item(key = "current") {
            AnimatedVisibility(current.isNotEmpty()) {
                PlainButton(
                    "返回当前通话",
                    { context.showCall(current) },
                    Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    icon = R.drawable.ic_call_filled,
                )
            }
        }
        if (!allowed) {
            item(key = "permission") {
                Empty(
                    R.drawable.ic_history,
                    "看不到通话记录",
                    "允许读取后，最近的通话会显示在这里。",
                    "允许读取",
                    askForLog,
                )
            }
            return@Screen
        }
        item(key = "search") {
            Column {
                SearchField(search, "搜索姓名或号码")
                FilterChip(
                    missedOnly,
                    { missedOnly = !missedOnly },
                    { Text("未接来电") },
                    Modifier.padding(vertical = 4.dp),
                    shape = ControlShape,
                )
            }
        }
        val rows = recents?.getOrNull() ?: return@Screen failure(recents)
        val query = search.text.trim().toString().lowercase(Locale.ROOT)
        val shown = rows.filter {
            (!missedOnly || it.call.type() == CallLog.Calls.MISSED_TYPE) &&
                "${it.number} ${it.name}".lowercase(Locale.ROOT).contains(query)
        }
        if (shown.isEmpty())
            item(key = "empty") {
                if (rows.isEmpty()) Empty(R.drawable.ic_history, "还没有通话记录", "打出或接到电话后，会显示在这里。")
                else Empty(R.drawable.ic_search, "没有符合的通话", "换个号码或姓名试试。")
            }
        items(shown, key = { it.call.id() }) { row ->
            RecentRow(row, Modifier.animateItem()) { picked = row }
        }
    }

    Keypad(navigator.keypad, { navigator.keypad = false }, dialer)
    RecentActions(picked, { picked = null }) { number ->
        navigator.dial(number)
        dialer.submit()
    }
}

@Composable
private fun RecentRow(recent: Recent, modifier: Modifier, onClick: () -> Unit) {
    val row = recent.call
    val missed = row.type() == CallLog.Calls.MISSED_TYPE
    val (icon, direction) =
        when (row.type()) {
            CallLog.Calls.INCOMING_TYPE -> R.drawable.ic_call_received to "呼入"
            CallLog.Calls.OUTGOING_TYPE -> R.drawable.ic_call_made to "呼出"
            CallLog.Calls.MISSED_TYPE -> R.drawable.ic_call_missed to "未接"
            CallLog.Calls.REJECTED_TYPE -> R.drawable.ic_block to "已拒接"
            else -> R.drawable.ic_call to "通话"
        }
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable(
                enabled = SMSPayloadPolicy.validDestination(recent.number),
                onClick = onClick,
            )
            .heightIn(min = 68.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(recent.name, recent.number, 44.dp)
        Column(Modifier.weight(1f)) {
            Text(
                recent.name.ifEmpty { "未知号码" },
                style = MaterialTheme.typography.titleMedium,
                color = if (missed) MaterialTheme.colorScheme.error else Color.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(icon), null, Modifier.size(16.dp), tint = soft)
                val length = CallFlowPresentation.duration(row.duration() * 1000)
                Text(
                    if (row.duration() > 0) "$direction · $length" else direction,
                    style = MaterialTheme.typography.bodySmall,
                    color = soft,
                )
            }
        }
        Text(
            LocalPhonePresentation.threadTime(row.date(), System.currentTimeMillis()),
            style = MaterialTheme.typography.bodySmall,
            color = soft,
        )
    }
}

@Composable
private fun RecentActions(
    row: Recent?,
    onDismiss: () -> Unit,
    onCall: (String) -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf<Question?>(null) }
    val askForWriting = permissionRequest(Manifest.permission.WRITE_CALL_LOG)
    Sheet(row, row?.name.orEmpty(), onDismiss) { recent ->
        val number = recent.number
        fun action(run: () -> Unit): () -> Unit = {
            onDismiss()
            run()
        }
        SheetAction(R.drawable.ic_call, "拨打", onClick = action { onCall(number) })
        SheetAction(
            R.drawable.ic_chat,
            "发短信",
            onClick = action { navigator.open(Route.Thread(number)) },
        )
        SheetAction(
            R.drawable.ic_content_copy,
            "复制号码",
            onClick =
                action {
                    context.copy(number)
                    overlays.notify("号码已复制")
                },
        )
        SheetAction(
            R.drawable.ic_person_add,
            "添加到联系人",
            onClick = action { context.open(LocalContacts.save(number), overlays, "没有通讯录应用") },
        )
        SheetAction(
            R.drawable.ic_block,
            "屏蔽或取消屏蔽",
            onClick =
                action {
                    if (BlockedNumberContract.canCurrentUserBlockNumbers(context))
                        question = blocking(context, overlays, number)
                    else overlays.notify("设为默认电话应用后才能管理屏蔽号码")
                },
        )
        SheetAction(
            R.drawable.ic_delete,
            "删除这条记录",
            danger = true,
            onClick =
                action {
                    if (!context.granted(Manifest.permission.WRITE_CALL_LOG)) askForWriting()
                    else
                        question =
                            Question("删除这条通话记录？", "删除后无法恢复。", "删除", danger = true) {
                                scope.launch {
                                    if (!delete(context, recent.call))
                                        overlays.notify("系统没有允许删除这条记录")
                                }
                            }
                },
        )
    }
    Ask(question) { question = null }
}

private suspend fun delete(context: Context, recent: LocalPhoneData.Recent): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val entry = ContentUris.withAppendedId(CallLog.Calls.CONTENT_URI, recent.id())
            context.contentResolver.delete(entry, null, null) > 0
        } catch (_: SecurityException) {
            false
        }
    }

private fun blocking(context: Context, overlays: Overlays, number: String): Question {
    val blocked = BlockedNumberContract.isBlocked(context, number)
    return Question(
        if (blocked) "取消屏蔽这个号码？" else "屏蔽这个号码？",
        if (blocked) "$number 又可以打来电话、发来短信。" else "$number 打来的电话和短信会被系统拦下。",
        if (blocked) "取消屏蔽" else "屏蔽",
        cancel = "返回",
        danger = !blocked,
    ) {
        try {
            if (blocked) BlockedNumberContract.unblock(context, number)
            else
                context.contentResolver.insert(
                    BlockedNumbers.CONTENT_URI,
                    ContentValues().apply { put(BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number) },
                )
        } catch (_: RuntimeException) {
            overlays.notify("系统没有允许修改屏蔽列表")
        }
    }
}

internal fun Context.showCall(id: String) =
    startActivity(
        Intent(this, CallScreenActivity::class.java).putExtra(CallScreenActivity.EXTRA_CALL_ID, id)
    )
