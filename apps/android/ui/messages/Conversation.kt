package moe.dov.telesim.phonecontrol

import android.content.Context
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** @param messages newest first */
internal data class Log(
    val messages: List<LocalPhonePresentation.Message>,
    val cards: Map<Int, String>,
    val name: String,
)

/**
 * What is being written to someone, and the message on its way. A message is sent once: an attempt
 * is recorded before it starts, and one without an answer is never repeated by itself.
 */
@Stable
internal class Conversation(private val app: Context, peer: String, body: String) {
    private val store = LocalPhoneStore(app)

    /** Empty until the first message to a new number went out. */
    var peer by mutableStateOf(peer)
        private set

    val address = TextFieldState()
    val body = TextFieldState(body.ifEmpty { store.draft(peer) })
    var card by mutableStateOf("")
    var attachment by mutableStateOf<Uri?>(null)
    var sending by mutableStateOf(false)
        private set

    var problem by mutableStateOf<String?>(null)

    /** Counts up when the list has to be read at once. */
    var version by mutableIntStateOf(0)
        private set

    private var pendingID = ""
    private var pendingBody = ""

    val recipient: String
        get() = peer.ifEmpty { address.text.trim().toString() }

    fun saveDraft() = store.draft(recipient, body.text.toString())

    fun send() {
        if (sending) return
        val text = body.text.toString()
        val native = DefaultSMSRole.held(app)
        val media = attachment
        val sim = card
        val numbers: List<String>
        val subscription: Int
        val id: String
        try {
            numbers = LocalMessagingPolicy.recipients(recipient)
            if (!native && (numbers.size > 1 || media != null))
                throw IllegalStateException("群发和附件要先把 TeleSIM 设为默认短信应用")
            if (!SMSPayloadPolicy.validBody(text) && (media == null || text.isNotBlank()))
                throw IllegalStateException("请输入短信内容，最多 2000 字")
            subscription =
                when {
                    sim.isNotEmpty() ->
                        DefaultCallAccount.smsSubscription(DefaultCallAccount.snapshot(app), sim)
                    native -> SubscriptionManager.getDefaultSmsSubscriptionId()
                    else -> -1
                }
            if (native && !DefaultCallAccount.validSubscription(subscription))
                throw IllegalStateException("请先选择用哪张 SIM 卡发送")
            val record = if (media == null) text else "$text\n[彩信附件]"
            id =
                store.reserve(
                    numbers.joinToString(";"),
                    record,
                    sim,
                    subscription,
                    System.currentTimeMillis(),
                )
        } catch (error: Exception) {
            problem = error.message
            return
        }
        val target = numbers.joinToString(";")
        pendingID = id
        pendingBody = text
        sending = true
        version++
        Sending.launch {
            val failure =
                if (native) submit(id, numbers, text, media, subscription)
                else command(id, target, text, sim)
            withContext(Dispatchers.Main) {
                sending = false
                pendingID = ""
                if (failure == null) {
                    if (body.text.contentEquals(text)) body.clearText()
                    attachment = null
                    store.draft(target, "")
                    if (peer.isEmpty()) peer = target
                } else problem = failure
                version++
            }
        }
    }

    private fun submit(
        id: String,
        numbers: List<String>,
        text: String,
        media: Uri?,
        subscription: Int,
    ): String? =
        try {
            if (media != null || numbers.size > 1)
                LocalMMS.send(app, id, numbers, text, media, subscription)
            else LocalSMSDispatcher.send(app, id, numbers.single(), text, subscription)
            null
        } catch (error: Exception) {
            store.state(id, "failed")
            error.message ?: "短信没有发出"
        }

    private fun command(id: String, number: String, text: String, sim: String): String? {
        val result =
            try {
                SMSCommandExecutor.execute(app, AgentCommand(id, "send_sms", "", number, text, sim))
            } catch (_: RuntimeException) {
                AgentCommandDispatcher.Result.failure("没有收到有效的发送回执")
            }
        store.complete(id, result.success())
        return if (result.success()) null else "发送没有得到确认：${result.error()}\n\n没有自动重发，请先核对对方是否收到。"
    }

    /** The part of [inbox] that belongs here, which spares the page an empty start. */
    fun known(inbox: Inbox): Log {
        val mine = own(inbox.messages).filter { it.type() != DRAFT }
        val used = mine.mapTo(HashSet()) { it.subscription() }
        return Log(mine, inbox.cards.filterKeys { it in used }, inbox.names[recipient] ?: recipient)
    }

    suspend fun read(): Log =
        withContext(Dispatchers.IO) {
            val messages =
                try {
                    LocalPhoneData.messages(app)
                } catch (_: RuntimeException) {
                    store.outgoing().sortedByDescending { it.date() }
                }
            val mine = own(messages).filter { it.type() != DRAFT }
            Log(mine, cards(app, mine), LocalContacts.name(app, recipient))
        }

    private fun own(
        messages: List<LocalPhonePresentation.Message>
    ): List<LocalPhonePresentation.Message> {
        val key = LocalPhonePresentation.peer(recipient)
        val addresses = messages.mapTo(HashSet()) { it.address() }
        addresses.retainAll { LocalPhonePresentation.peer(it) == key }
        return messages.filter { it.address() in addresses }
    }

    suspend fun markRead(messages: List<LocalPhonePresentation.Message>) =
        withContext(Dispatchers.IO) {
            try {
                LocalSMSProvider.read(app, messages)
                LocalSMSProvider.readMMS(app, messages)
                store.markRead(messages)
                LocalSMSNotifications.clear(app, recipient)
            } catch (error: RuntimeException) {
                BridgeLog.error("local_sms_mark_read_failed", error)
            }
        }

    /** After the page was recreated nobody waits for the answer any more; the record has it. */
    fun recover() {
        if (pendingID.isEmpty() || sending) return
        val attempt = store.outgoing().firstOrNull { it.id() == pendingID } ?: return
        if (attempt.state() != "sent" && attempt.state() != "delivered") return
        if (body.text.contentEquals(pendingBody)) body.clearText()
        pendingID = ""
    }

    fun download(id: String) = work { LocalMMS.download(app, id) }

    fun delete(messages: List<LocalPhonePresentation.Message>) = work {
        messages.forEach { LocalSMSProvider.delete(app, it) }
    }

    fun deleteAll() = work {
        own(LocalPhoneData.messages(app)).forEach { LocalSMSProvider.delete(app, it) }
    }

    private fun work(task: () -> Unit) {
        Sending.launch {
            val failure =
                try {
                    task()
                    null
                } catch (error: Exception) {
                    error.message ?: "暂时无法完成，请稍后再试"
                }
            withContext(Dispatchers.Main) {
                problem = failure
                version++
            }
        }
    }

    companion object {
        private const val DRAFT = 3

        /** Outlives the page: leaving it must not lose track of a message on its way. */
        private val Sending = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

        fun saver(app: Context) =
            listSaver<Conversation, String>(
                save = {
                    listOf(
                        it.peer,
                        it.address.text.toString(),
                        it.body.text.toString(),
                        it.card,
                        it.attachment?.toString().orEmpty(),
                        it.pendingID,
                        it.pendingBody,
                    )
                },
                restore = { saved ->
                    val (peer, address, body, card, attachment) = saved
                    Conversation(app, peer, body).apply {
                        this.address.edit { append(address) }
                        this.card = card
                        this.attachment = attachment.ifEmpty { null }?.let(Uri::parse)
                        pendingID = saved[5]
                        pendingBody = saved[6]
                    }
                },
            )
    }
}
