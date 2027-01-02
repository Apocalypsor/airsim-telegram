package moe.dov.telesim.phonecontrol

import android.Manifest
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import moe.dov.telesim.R

@Composable
internal fun ContactsPage(pick: Boolean) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    val search = rememberTextFieldState()
    var starred by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<LocalContacts.Entry?>(null) }
    val allowed = polled { context.granted(Manifest.permission.READ_CONTACTS) }
    val askForContacts = permissionRequest(Manifest.permission.READ_CONTACTS)
    val query = search.text.trim().toString()
    val contacts =
        provided(Phone.CONTENT_URI, allowed, query, starred) {
            if (allowed) LocalContacts.list(it, query, starred) else emptyList()
        }

    Screen(if (pick) "选择收件人" else "联系人", onBack = navigator::back) {
        if (!allowed) {
            item {
                Empty(
                    R.drawable.ic_contacts,
                    "看不到联系人",
                    "允许读取后，可以按姓名拨号和发短信。",
                    "允许读取",
                    askForContacts,
                )
            }
            return@Screen
        }
        item(key = "search") {
            Column {
                SearchField(search, "搜索姓名或号码")
                FilterChip(
                    starred,
                    { starred = !starred },
                    { Text("已收藏") },
                    Modifier.padding(vertical = 4.dp),
                    shape = ControlShape,
                )
            }
        }
        val rows = contacts?.getOrNull() ?: return@Screen failure(contacts)
        if (rows.isEmpty()) item { Empty(R.drawable.ic_person, "没有符合的联系人", "换个姓名或号码试试。") }
        items(rows) { row ->
            Row(
                Modifier.fillMaxWidth()
                    .clip(CardShape)
                    .clickable {
                        if (pick) {
                            navigator.picked = row.number()
                            navigator.back()
                        } else chosen = row
                    }
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(row.name(), row.number(), 44.dp)
                Column {
                    Text(row.name(), style = MaterialTheme.typography.titleMedium)
                    Text(
                        row.number(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    Sheet(chosen, chosen?.name().orEmpty(), { chosen = null }) { contact ->
        SheetAction(R.drawable.ic_call, "拨号") {
            chosen = null
            navigator.dial(contact.number())
        }
        SheetAction(R.drawable.ic_chat, "发短信") {
            chosen = null
            navigator.open(Route.Thread(contact.number()))
        }
        SheetAction(R.drawable.ic_edit, "查看和编辑") {
            chosen = null
            context.open(LocalContacts.view(contact), overlays, "没有通讯录应用")
        }
    }
}

/** What a list shows instead of its rows when they could not be read. */
internal fun LazyListScope.failure(rows: Result<*>?) {
    if (rows?.isFailure == true) item { Empty(R.drawable.ic_error, "暂时读不到", "请检查系统权限，稍后会自动再试。") }
}
