package moe.dov.telesim.phonecontrol

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val overlays = Overlays()
    private lateinit var navigator: Navigator
    private lateinit var setup: Setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        navigator = Navigator(savedInstanceState)
        setup =
            Setup(
                this,
                navigator,
                overlays,
                savedInstanceState?.getBoolean(SHIZUKU_CHECKED) ?: false,
            )
        // A restored page already holds what the link filled in, plus the user's edits.
        if (savedInstanceState == null || !isPairingLink(intent)) follow(intent)
        show(overlays) {
            App(navigator)
            Ask(setup.question) { setup.question = null }
        }
        lifecycleScope.launch { setup.run() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        follow(intent)
    }

    override fun onResume() {
        super.onResume()
        // Android may have refused to start it while the app was in the background.
        StandaloneAgentService.start(this)
        setup.scanInbox()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        navigator.save(outState)
        outState.putBoolean(SHIZUKU_CHECKED, setup.shizukuChecked)
        super.onSaveInstanceState(outState)
    }

    private fun follow(intent: Intent) {
        if (isPairingLink(intent)) {
            // Consumed once: a start from Recents must not bring an old code back.
            setIntent(Intent(this, MainActivity::class.java))
            val old = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
            if (old || TelegramBinder.running()) return
            val link = TelegramPairing.link(intent.dataString)
            navigator.show(Tab.STATUS)
            navigator.open(
                if (link == null) Route.Bind(form = true, problem = "配对链接无效，请在 Telegram 重新获取")
                else Route.Bind(form = true, link.server(), link.code())
            )
            return
        }
        when (intent.getStringExtra("local_open_page")) {
            "MESSAGES" -> navigator.show(Tab.MESSAGES)
            "CALLS" -> navigator.show(Tab.CALLS)
        }
        val number = intent.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart
        if (number != null) navigator.dial(number)
        else if (intent.action == Intent.ACTION_DIAL) navigator.dial("")
    }

    private fun isPairingLink(intent: Intent) = intent.scheme == TelegramPairing.LINK_SCHEME

    private companion object {
        const val SHIZUKU_CHECKED = "shizuku_startup_checked"
    }
}
