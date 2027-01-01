package moe.dov.telesim.phonecontrol;

import java.time.Instant;

/** Plain UTF-8 text, no PCM, system-wide audio dump or unredacted call data. */
final class AudioWatchdogReport {
    private AudioWatchdogReport() {}

    static String compose(String version, int sdk, String manufacturer, String model, String log) {
        return DebugRedactor.sanitize(
                "TeleSIM Android VERBOSE diagnostics\nexported_at="
                        + Instant.now()
                        + "\napp="
                        + version
                        + "\nandroid_sdk="
                        + sdk
                        + "\nmanufacturer="
                        + manufacturer
                        + "\nmodel="
                        + model
                        + "\n\n"
                        + "Watchdog: checks every 2s during one confirmed remote PCM/native call.\n"
                        + "Repairs: obey the selected output policy. preserve_volume never changes"
                        + " user volume/mute; minimum_nonzero_volume maintains the lowest nonzero"
                        + " unmuted index. Recover privileged transport when unavailable.\n"
                        + "Limits: 3 attempts/session, 15s cooldown; no audio-service restart, PCM"
                        + " restart or automatic hangup.\n"
                        + "verified_muted reports OS stream flags only;"
                        + " acoustic_check=unavailable.\n"
                        + "output_only checks native earpiece/speaker indices without changing"
                        + " microphone or PCM gain. output_fallback=true means local sound may"
                        + " remain.\n"
                        + "isolate_local verifies microphone mute plus zero native earpiece/speaker"
                        + " indices; framework stream mute and PCM gain are unchanged. Hardware"
                        + " acceptance is required per device.\n"
                        + "preserve_volume cannot guarantee local acoustic silence.\n"
                        + "verified_minimum reports the intended audible volume index only, NOT"
                        + " acoustic silence or PCM quality.\n"
                        + "pcm_capture=all_zero/near_zero means cumulative PCM16 peak 0/1; byte"
                        + " flow or verified uplink route does NOT prove audible downlink/playback."
                        + " Silence alone never triggers repair.\n"
                        + "pcm_failure/pcm_error_phase/pcm_error_code retain the last native audio"
                        + " failure across client_closed and retries until actual audio READY; only"
                        + " bounded labels/classes are exported, never arbitrary OEM messages.\n"
                        + "permission_denied indicates an OS permission rejection;"
                        + " telephony_tx_unavailable/rejected indicates missing/rejected cellular"
                        + " uplink; capture/playback_* identifies endpoint initialization/start"
                        + " failure. Listener running is NOT audio READY.\n"
                        + "Unknown/OEM failures are NOT proof of successful repair.\n"
                        + "Snapshots are kept locally even when general Debug is off; rotated log"
                        + " is bounded.\n\n"
                        + "--- LOCAL VERBOSE LOG ---\n"
                        + (log == null ? "" : log));
    }
}
