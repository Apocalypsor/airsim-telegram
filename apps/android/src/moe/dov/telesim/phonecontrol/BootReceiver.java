package moe.dov.telesim.phonecontrol;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        BridgeLog.initialize(context);
        BridgeLog.info("boot_receiver action=" + (intent == null ? "" : intent.getAction()));
        StandaloneAgentService.start(context);
    }
}
