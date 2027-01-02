package moe.dov.telesim.phonecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity

/** One conversation on its own, opened by a notification or by another app. */
class LocalSMSActivity : ComponentActivity() {
    private lateinit var navigator: Navigator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.data?.takeIf { it.scheme in setOf("sms", "smsto", "mms", "mmsto") }
        val address =
            link?.schemeSpecificPart?.substringBefore('?') ?: intent.getStringExtra("address")
        val start = Route.Thread(address.orEmpty(), intent.getStringExtra("sms_body").orEmpty())
        navigator = Navigator(savedInstanceState, start, leave = ::finish)
        show(Overlays()) { App(navigator) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        navigator.save(outState)
        super.onSaveInstanceState(outState)
    }
}
