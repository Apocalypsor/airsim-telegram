package moe.dov.telesim.phonecontrol

import android.Manifest
import android.content.Context
import android.content.Intent
import android.telephony.SmsMessage
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import moe.dov.telesim.R

private val BubbleShape = RoundedRectangle(22.dp)
private val ComposerShape = RoundedRectangle(28.dp)

/** A pause after which a message starts a new passage with its own time. */
private const val PASSAGE = 60 * 60 * 1000L

@Composable
internal fun ThreadPage(route: Route.Thread) {
    val app = LocalContext.current.applicationContext
    val navigator = LocalNavigator.current
    val conversation =
        rememberSaveable(saver = Conversation.saver(app)) {
            Conversation(app, route.address, route.body)
        }
    val log = rememberLog(conversation)
    var options by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<LocalPhonePresentation.Message?>(null) }
    var question by remember { mutableStateOf<Question?>(null) }
    var composer by remember { mutableIntStateOf(0) }
    val readable = polled { app.granted(Manifest.permission.READ_SMS) }
    val askForMessages = permissionRequest(Manifest.permission.READ_SMS)
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 72.dp
    val list = rememberLazyListState()
    val messages = log?.messages.orEmpty()
    val fresh = conversation.peer.isEmpty()

    LifecycleResumeEffect(conversation) { onPauseOrDispose { conversation.saveDraft() } }
    LaunchedEffect(navigator.picked) {
        val number = navigator.picked ?: return@LaunchedEffect
        conversation.address.edit {
            if (length > 0) append(";")
            append(number)
        }
        navigator.picked = null
    }
    LaunchedEffect(messages.firstOrNull()?.id()) {
        // Follows the conversation, unless the user is reading further up.
        if (list.firstVisibleItemIndex <= 1) list.animateScrollToItem(0)
    }

    Floor(
        Modifier.imePadding(),
        floating = {
            TopBar(
                if (fresh) "新短信" else log?.name ?: conversation.peer,
                contentEdge(),
                navigator::back,
                { 1f },
                { GlassIconButton(R.drawable.ic_more_vert, "会话选项", { options = true }) },
            ) {
                if (!fresh)
                    Avatar(
                        log?.name.orEmpty(),
                        conversation.peer,
                        40.dp,
                        Modifier.arriving(LocalPhonePresentation.peer(route.address)),
                    )
            }
            Composer(conversation, Modifier.onSizeChanged { composer = it.height })
        },
    ) {
        Column {
            if (fresh) Recipient(conversation, Modifier.padding(top = top))
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                list,
                PaddingValues(
                    start = contentEdge(),
                    end = contentEdge(),
                    top = if (fresh) 12.dp else top,
                    bottom = with(LocalDensity.current) { composer.toDp() } + 8.dp,
                ),
                reverseLayout = true,
            ) {
                itemsIndexed(messages, key = { _, it -> it.id() }) { index, message ->
                    Message(
                        message,
                        older = messages.getOrNull(index + 1),
                        newer = messages.getOrNull(index - 1),
                        card = LocalPhonePresentation.simLabel(message, log?.cards.orEmpty()),
                        modifier = Modifier.animateItem(),
                        onOpen = {
                            if (message.state() == "mms_pending")
                                question =
                                    Question("下载彩信？", "会用这张卡的彩信服务，可能产生流量或彩信费用。", "下载") {
                                        conversation.download(message.id())
                                    }
                            else if (message.id().startsWith("mms-"))
                                navigator.open(Route.Mms(message.id()))
                        },
                        onHold = { chosen = message },
                    )
                }
                if (!readable)
                    item {
                        Column(Modifier.padding(bottom = 16.dp)) {
                            PlainButton(
                                "允许读取以前的短信",
                                askForMessages,
                                Modifier.fillMaxWidth(),
                                Tone.TONAL,
                            )
                        }
                    }
            }
        }
    }

    ThreadOptions(options, conversation, { options = false }) { question = it }
    MessageActions(chosen, { chosen = null }) { message ->
        question = deletion("删除这条短信？", app, conversation) { conversation.delete(listOf(message)) }
    }
    Ask(question) { question = null }
    Ask(conversation.problem?.let { Question("没有完成", it, "知道了", cancel = null) }) {
        conversation.problem = null
    }
}

@Composable
private fun rememberLog(conversation: Conversation): Log? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val inbox = LocalNavigator.current.inbox
    val known = remember { if (inbox == null) null else conversation.known(inbox) }
    val log by
        produceState(known, conversation.recipient, conversation.version) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val log = conversation.read()
                    value = log
                    conversation.recover()
                    conversation.markRead(log.messages)
                    delay(2_500)
                }
            }
        }
    return log
}

@Composable
private fun Recipient(conversation: Conversation, modifier: Modifier) {
    val navigator = LocalNavigator.current
    Row(
        modifier.padding(horizontal = contentEdge()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Field(
            conversation.address,
            "收件人号码",
            Modifier.weight(1f),
            hint = "多个号码用分号隔开",
            enabled = !conversation.sending,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone),
        )
        IconButton({ navigator.open(Route.Contacts(pick = true)) }, Modifier.size(52.dp)) {
            Icon(painterResource(R.drawable.ic_contacts), "从联系人选择")
        }
    }
}

@Composable
private fun Message(
    message: LocalPhonePresentation.Message,
    older: LocalPhonePresentation.Message?,
    newer: LocalPhonePresentation.Message?,
    card: String,
    modifier: Modifier,
    onOpen: () -> Unit,
    onHold: () -> Unit,
) {
    val incoming = message.type() == 1
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val (background, content) =
        when {
            message.state() == "failed" -> scheme.errorContainer to scheme.onErrorContainer
            incoming -> scheme.surfaceContainerLow to scheme.onSurface
            MaterialTheme.palette.dark -> scheme.tertiaryContainer to scheme.onTertiaryContainer
            else -> scheme.tertiary to scheme.onTertiary
        }
    val last =
        newer == null || newer.type() != message.type() || newer.date() - message.date() > PASSAGE
    val settled = message.state() == "sent" || message.state() == "delivered"
    Column(
        modifier.fillMaxWidth().padding(top = if (older?.type() == message.type()) 3.dp else 12.dp),
        horizontalAlignment = if (incoming) Alignment.Start else Alignment.End,
    ) {
        if (older == null || message.date() - older.date() > PASSAGE)
            Text(
                LocalPhonePresentation.time(message.date()),
                Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        Text(
            remember(message.body(), content) { linked(message.body()) },
            Modifier.widthIn(max = 320.dp)
                .clip(BubbleShape)
                .background(background)
                .combinedClickable(
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onHold()
                    },
                    onLongClickLabel = "短信操作",
                    onClick = onOpen,
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            color = content,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (last || (!incoming && !settled)) {
            val state = if (incoming) "" else LocalPhonePresentation.stateLabel(message.state())
            val caption = listOf(state, card).filter { it.isNotEmpty() }.joinToString(" · ")
            if (caption.isNotEmpty())
                Text(
                    caption,
                    Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (message.state() == "failed") scheme.error else scheme.onSurfaceVariant,
                )
        }
    }
}

/** The text with its web addresses and phone numbers as links. */
private fun linked(text: String): AnnotatedString {
    // The search takes longer than everything else about a message, and most have nothing to find.
    if ('.' !in text && "://" !in text && text.count(Char::isDigit) < 5)
        return AnnotatedString(text)
    val spans = SpannableString(text)
    Linkify.addLinks(spans, Linkify.WEB_URLS or Linkify.PHONE_NUMBERS)
    val style = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        append(text)
        for (span in spans.getSpans(0, text.length, URLSpan::class.java)) addLink(
            LinkAnnotation.Url(span.url, style),
            spans.getSpanStart(span),
            spans.getSpanEnd(span),
        )
    }
}

@Composable
private fun BoxScope.Composer(conversation: Conversation, modifier: Modifier) {
    val activity = LocalActivity.current ?: return
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val askForSending = permissionRequest(Manifest.permission.SEND_SMS)
    val documents =
        rememberLauncherForActivityResult(OpenDocument()) { file ->
            if (file == null) return@rememberLauncherForActivityResult
            conversation.attachment = file
            try {
                // So it can still be read if Android restarts the app before it is sent.
                activity.contentResolver.takePersistableUriPermission(
                    file,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // Some providers only grant access for now, which is enough to send it.
            }
        }
    Column(
        modifier
            .align(Alignment.BottomCenter)
            .padding(horizontal = contentEdge() - 4.dp)
            .navigationBarsPadding()
            .padding(vertical = 8.dp)
            .glass(ComposerShape, Glass.BAR)
            .fillMaxWidth()
            .padding(6.dp)
    ) {
        CardPicker(conversation)
        AnimatedVisibility(conversation.attachment != null) {
            Row(
                Modifier.padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("已添加附件，按彩信发送", style = MaterialTheme.typography.bodySmall)
                IconButton({ conversation.attachment = null }) {
                    Icon(painterResource(R.drawable.ic_close), "移除附件", Modifier.size(18.dp))
                }
            }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            IconButton(
                {
                    if (DefaultSMSRole.held(activity))
                        documents.launch(arrayOf("image/*", "audio/*", "video/*"))
                    else DefaultSMSRole.request(activity)
                },
                Modifier.size(48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_add), "添加附件")
            }
            BasicTextField(
                conversation.body,
                Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp, vertical = 12.dp)
                    .semantics { contentDescription = "短信内容" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                keyboardOptions =
                    KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 5),
                cursorBrush = SolidColor(scheme.tertiary),
                decorator = { field ->
                    if (conversation.body.text.isEmpty())
                        Text("短信", color = scheme.onSurfaceVariant)
                    field()
                },
            )
            val ready =
                !conversation.sending &&
                    (conversation.body.text.isNotBlank() || conversation.attachment != null)
            Box(
                Modifier.size(48.dp)
                    .clip(ControlShape)
                    .background(if (ready) scheme.tertiary else scheme.surfaceContainerHighest)
                    .clickable(ready, role = Role.Button) {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        if (activity.granted(Manifest.permission.SEND_SMS)) conversation.send()
                        else askForSending()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_arrow_upward),
                    "发送",
                    tint = if (ready) scheme.onTertiary else scheme.onSurfaceVariant,
                )
            }
        }
        val (parts, _, left) = SmsMessage.calculateLength(conversation.body.text, false)
        if (conversation.attachment == null && (parts > 1 || left <= 20))
            Text(
                "$parts 条短信，还能写 $left 字",
                Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
            )
    }
}

/** Only there when the phone has more than one card to send from. */
@Composable
private fun CardPicker(conversation: Conversation) {
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    val cards =
        polled(interval = 5_000) { DefaultCallAccount.snapshot(context).accounts() }
            .filter { DefaultCallAccount.validSubscription(it.subscriptionId()) }
    if (cards.size < 2) return
    val selected = cards.firstOrNull { it.key() == conversation.card }
    Row(
        Modifier.clip(ControlShape)
            .clickable(role = Role.Button) { choosing = true }
            .heightIn(min = 44.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(R.drawable.ic_sim_card), null, Modifier.size(16.dp))
        Text(selected?.label() ?: "系统默认短信卡", style = MaterialTheme.typography.labelMedium)
        Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(16.dp))
    }
    Sheet(Unit.takeIf { choosing }, "用哪张卡发送", { choosing = false }) {
        SheetChoice("系统默认短信卡", "", conversation.card.isEmpty()) {
            conversation.card = ""
            choosing = false
        }
        for (card in cards) SheetChoice(card.label(), card.number(), card == selected) {
            conversation.card = card.key()
            choosing = false
        }
    }
}

@Composable
private fun ThreadOptions(
    open: Boolean,
    conversation: Conversation,
    onDismiss: () -> Unit,
    ask: (Question?) -> Unit,
) {
    val activity = LocalActivity.current ?: return
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    Sheet(Unit.takeIf { open }, "会话选项", onDismiss) {
        SheetAction(R.drawable.ic_person_add, "添加到联系人") {
            onDismiss()
            activity.open(LocalContacts.save(conversation.recipient), overlays, "没有通讯录应用")
        }
        if (!DefaultSMSRole.held(activity))
            SheetAction(R.drawable.ic_apps, "设为默认短信应用") {
                onDismiss()
                DefaultSMSRole.request(activity)
            }
        SheetAction(R.drawable.ic_delete, "删除会话", danger = true) {
            onDismiss()
            ask(
                deletion("删除整个会话？", activity, conversation) {
                    conversation.deleteAll()
                    navigator.back()
                }
            )
        }
    }
}

@Composable
private fun MessageActions(
    message: LocalPhonePresentation.Message?,
    onDismiss: () -> Unit,
    onDelete: (LocalPhonePresentation.Message) -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val overlays = LocalOverlays.current
    Sheet(message, "短信操作", onDismiss) { chosen ->
        SheetAction(R.drawable.ic_content_copy, "复制") {
            onDismiss()
            context.copy(chosen.body())
            overlays.notify("短信已复制")
        }
        SheetAction(R.drawable.ic_forward, "转发") {
            onDismiss()
            navigator.open(Route.Thread("", chosen.body()))
        }
        SheetAction(R.drawable.ic_share, "分享") {
            onDismiss()
            val send =
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, chosen.body())
            context.startActivity(Intent.createChooser(send, "分享短信"))
        }
        SheetAction(R.drawable.ic_delete, "删除", danger = true) {
            onDismiss()
            onDelete(chosen)
        }
    }
}

private fun deletion(
    title: String,
    context: Context,
    conversation: Conversation,
    delete: () -> Unit,
): Question? {
    if (DefaultSMSRole.held(context))
        return Question(title, "附件会一起删除，无法恢复。", "删除", danger = true, onConfirm = delete)
    conversation.problem = "先把 TeleSIM 设为默认短信应用，才能删除短信。"
    return null
}
