package moe.dov.telesim.phonecontrol;

import android.content.Context;

final class LocalCallAudioController {
    private final ShizukuBridgeManager privilegedBridge;
    private boolean silencing;

    LocalCallAudioController(Context context) {
        privilegedBridge = ShizukuBridgeManager.get(context);
    }

    /** The privileged coordinator picks the volume policy. */
    synchronized void update(boolean shouldSilence) {
        if (shouldSilence == silencing) return;
        silencing = shouldSilence;
        privilegedBridge.setLocalOutputMuted(shouldSilence);

        BridgeLog.info(
                "local_call_output_requested target_suppressed="
                        + shouldSilence
                        + " policy=selected_in_privileged_coordinator"
                        + " backend=privileged");
    }

    synchronized void reassertIfSilencing() {
        if (silencing) privilegedBridge.setLocalOutputMuted(true);
    }

    void updateWatchdog(boolean active, String key, String sessions) {
        privilegedBridge.updateAudioWatchdog(active, key, sessions);
    }
}
