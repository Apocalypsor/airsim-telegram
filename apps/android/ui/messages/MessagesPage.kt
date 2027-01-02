package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import moe.dov.telesim.R

internal data class Inbox(
    val messages: List<LocalPhonePresentation.Message>,
    val threads: List<LocalPhonePresentation.ThreadRow>,
    val names: Map<String, String>,
    val cards: Map<Int, String>,
)

@Composable
internal fun MessagesPage() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val search = rememberTextFieldState()
    var options by remember { mutableStateOf(false) }
    val allowed = polled { context.granted(Manifest.permission.READ_SMS) }
    val askForMessages = permissionRequest(Manifest.permission.READ_SMS)
    val inbox = provided(Uri.parse("content://mms-sms"), allowed) { read(it) }
    SideEffect { navigator.inbox = inbox?.getOrNull() }

    Screen(
        "短信",
        actions = { GlassIconButton(R.drawable.ic_more_vert, "短信选项", { options = true }) },
        floating = {
            GlassButton(
                { navigator.open(Route.Thread("")) },
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = contentEdge())
                    .padding(bottom = bottomEdge() + LocalBottomSpace.current + 16.dp)
                    .height(56.dp),
                tint = MaterialTheme.colorScheme.tertiary,
                contentColor = MaterialTheme.colorScheme.onTertiary,
            ) {
                Icon(
                    painterResource(R.drawable.ic_edit_square),
                    null,
                    Modifier.padding(start = 20.dp).size(22.dp),
                )
                Text("写短信", Modifier.padding(end = 22.dp))
            }
        },
    ) {
        if (!allowed) {
            item(key = "permission") {
                Empty(
                    R.drawable.ic_chat_bubble,
                    "看不到短信",
                    "允许读取后，短信会显示在这里。不允许也能写短信。",
                    "允许读取",
                    askForMessages,
                )
            }
            return@Screen
        }
        item(key = "search") {
            SearchField(search, "搜索号码或短信", Modifier.padding(bottom = 8.dp))
        }
        val rows = inbox?.getOrNull() ?: return@Screen failure(inbox)
        val query = search.text.trim().toString().lowercase(Locale.ROOT)
        val threads = rows.matching(query)
        if (threads.isEmpty())
            item(key = "empty") {
                if (query.isEmpty())
                    Empty(R.drawable.ic_chat_bubble, "还没有短信", "收到的短信会显示在这里，也会转到 Telegram。")
                else Empty(R.drawable.ic_search, "没有找到短信", "换个号码或关键词试试。")
            }
        items(threads, key = { it.key() }) { thread ->
            ThreadRow(thread, rows, Modifier.animateItem()) {
                navigator.open(Route.Thread(thread.address()))
            }
        }
    }
    MessageOptions(options) { options = false }
}

private fun read(context: Context): Inbox {
    val messages = LocalPhoneData.messages(context)
    return Inbox(
        messages,
        LocalPhonePresentation.threads(messages),
        messages.map { it.address() }.distinct().associateWith { LocalContacts.name(context, it) },
        cards(context, messages),
    )
}

/** Only what the provider says about each message, never the card used for sending. */
internal fun cards(context: Context, messages: List<LocalPhonePresentation.Message>) =
    messages
        .map { it.subscription() }
        .distinct()
        .associateWith { LocalSubscriptions.incoming(context, it).slot() }

private fun Inbox.matching(query: String): List<LocalPhonePresentation.ThreadRow> {
    if (query.isEmpty()) return threads
    val hits =
        messages
            .filter {
                "${it.address()} ${names[it.address()]} ${it.body()} ${cards[it.subscription()]}"
                    .lowercase(Locale.ROOT)
                    .contains(query)
            }
            .mapTo(HashSet()) { LocalPhonePresentation.peer(it.address()) }
    return threads.filter { it.key() in hits }
}

@Composable
private fun ThreadRow(
    thread: LocalPhonePresentation.ThreadRow,
    inbox: Inbox,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val unread = thread.unread() > 0
    val name = inbox.names[thread.address()].orEmpty()
    val card = LocalPhonePresentation.simLabel(thread.latest(), inbox.cards)
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val weight = if (unread) FontWeight.SemiBold else null
    Row(
        modifier
            .fillMaxWidth()
            .clip(CardShape)
            .clickable(onClick = onClick)
            .heightIn(min = 76.dp)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name, thread.address(), 48.dp, Modifier.departing(thread.key()))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The name gives way first, so card and time always stay in view.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        name.ifEmpty { thread.address() },
                        Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = weight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (card.isNotEmpty())
                        Text(
                            card,
                            Modifier.padding(start = 8.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = soft,
                        )
                }
                Text(
                    LocalPhonePresentation.threadTime(
                        thread.latest().date(),
                        System.currentTimeMillis(),
                    ),
                    Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unread) MaterialTheme.colorScheme.tertiary else soft,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    thread.latest().body().replace('\n', ' '),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = weight,
                    color = if (unread) MaterialTheme.colorScheme.onSurface else soft,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (unread)
                    Box(
                        Modifier.padding(start = 10.dp)
                            .size(9.dp)
                            .clip(ControlShape)
                            .background(MaterialTheme.colorScheme.tertiary)
                            .semantics { contentDescription = "${thread.unread()} 条未读" }
                    )
            }
        }
    }
}

@Composable
private fun MessageOptions(open: Boolean, onDismiss: () -> Unit) {
    val activity = LocalActivity.current ?: return
    val overlays = LocalOverlays.current
    Sheet(Unit.takeIf { open }, "短信选项", onDismiss) {
        if (DefaultSMSRole.held(activity))
            SheetAction(R.drawable.ic_apps, "管理默认应用") {
                onDismiss()
                activity.open(
                    Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                    overlays,
                    "请在系统设置里管理默认应用",
                )
            }
        else
            SheetAction(R.drawable.ic_apps, "设为默认短信应用") {
                onDismiss()
                DefaultSMSRole.request(activity)
            }
    }
}
