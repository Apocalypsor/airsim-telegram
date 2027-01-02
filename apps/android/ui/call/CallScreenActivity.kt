package moe.dov.telesim.phonecontrol

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.telecom.PhoneAccountHandle
import android.telecom.VideoProfile
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The call in front of the user. Every action names the call it is for. */
class CallScreenActivity : ComponentActivity() {
    private val overlays = Overlays()
    private var callID by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        callID =
            savedInstanceState?.getString(CALL_ID) ?: intent.getStringExtra(EXTRA_CALL_ID).orEmpty()
        show(overlays, dark = true) {
            CallPage(callID, CallActions(this, overlays) { callID = it }, onEnded = ::finish)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_CALL_ID)?.let { callID = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(CALL_ID, callID)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_CALL_ID = "moe.dov.telesim.phonecontrol.SCREEN_CALL_ID"
        private const val CALL_ID = "call_id"
    }
}

/** What the buttons do. Telecom may refuse any of it, and the user is told why. */
internal class CallActions(
    private val activity: CallScreenActivity,
    private val overlays: Overlays,
    val onSwitch: (String) -> Unit,
) {
    fun answer(id: String) = attempt {
        LocalCallController.require(id).answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun reject(id: String, reply: String? = null) = attempt {
        LocalCallController.require(id).reject(reply != null, reply)
    }

    fun end(id: String) = attempt { LocalCallController.require(id).disconnect() }

    fun hold(id: String) = attempt { LocalCallController.hold(id) }

    fun merge(id: String, other: String) = attempt { LocalCallController.merge(id, other) }

    fun mute(muted: Boolean) = attempt { TeleSIMInCallService.localMicrophoneMuted(muted) }

    fun route(route: Int) = attempt { TeleSIMInCallService.localAudioRoute(route) }

    fun choose(id: String, account: DefaultCallAccount.Account) = attempt {
        LocalCallController.require(id).phoneAccountSelected(account.handle(), false)
    }

    fun startTone(id: String, key: Char) = attempt { LocalCallController.tone(id, key, true) }

    /** Also stops a tone whose call is no longer active. */
    fun stopTone(id: String) = attempt { CallRepository.localCall(id)?.stopDtmfTone() }

    fun leave() = activity.finish()

    /** Opens a tab of the app, which the lock screen has to let through first. */
    fun open(tab: String) {
        val page =
            Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("local_open_page", tab)
        val keyguard = activity.getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) return activity.startActivity(page)
        keyguard.requestDismissKeyguard(
            activity,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = activity.startActivity(page)
            },
        )
    }

    private fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (error: RuntimeException) {
            overlays.notify(error.message ?: "暂时无法完成")
        }
    }
}

/** One look at a call, as Telecom reports no changes that the page could observe. */
internal data class CallView(
    val id: String,
    val number: String,
    val account: PhoneAccountHandle?,
    val conference: Boolean,
    val state: Int,
    val seconds: Long,
    val muted: Boolean?,
    val route: Int,
    val routes: Int,
    val holdable: Boolean,
    val mergeable: List<Pair<String, String>>,
    val replies: Boolean,
    val others: List<Pair<String, String>>,
) {
    val ringing = state == Call.STATE_RINGING
    val dialing = TelecomStateMapper.toWireState(state) == "dialing"
    val held = state == Call.STATE_HOLDING
    val active = state == Call.STATE_ACTIVE

    companion object {
        /** The call [wanted], or the next one when it has ended. Null when none is left. */
        fun of(wanted: String): CallView? {
            val live = LocalCallController.liveIDs()
            val id = if (wanted in live) wanted else live.firstOrNull() ?: return null
            val call = CallRepository.localCall(id) ?: return null
            val state = CallRepository.state(id)
            val since = call.details?.connectTimeMillis ?: 0
            val audio = TeleSIMInCallService.localAudioState()
            return CallView(
                id,
                CallRepository.number(id),
                call.details?.accountHandle,
                call.children.isNotEmpty(),
                state,
                if (since > 0) (System.currentTimeMillis() - since).coerceAtLeast(0) / 1000 else 0,
                audio?.isMuted,
                audio?.route ?: 0,
                audio?.supportedRouteMask ?: 0,
                state == Call.STATE_HOLDING ||
                    state == Call.STATE_ACTIVE &&
                        LocalCallController.can(call, Call.Details.CAPABILITY_HOLD),
                call.conferenceableCalls
                    .map(CallRepository::id)
                    .filter { it.isNotEmpty() }
                    .map { it to CallRepository.number(it) },
                LocalCallController.can(call, Call.Details.CAPABILITY_RESPOND_VIA_TEXT),
                (live - id).map { it to describe(it) },
            )
        }

        private fun describe(id: String) =
            CallRepository.number(id) +
                when (CallRepository.state(id)) {
                    Call.STATE_RINGING -> " · 来电"
                    Call.STATE_HOLDING -> " · 已保持"
                    else -> " · 通话中"
                }
    }
}

/** Who is calling on which card. Looked up once, as it asks the contacts and the system. */
internal class Caller(context: Context, call: CallView) {
    val name =
        when {
            call.number.isNotEmpty() -> LocalContacts.name(context, call.number)
            call.conference -> "电话会议"
            else -> "未知号码"
        }

    /** The same as [name] for someone who is not in the contacts. */
    val number = call.number.ifEmpty { name }

    /** What the name does not say yet. */
    val facts: String

    init {
        val slot = DefaultCallAccount.slotIndex(context, call.account)
        facts =
            listOfNotNull(number.takeIf { it != name }, "SIM ${slot + 1}".takeIf { slot >= 0 })
                .joinToString(" · ")
    }
}
