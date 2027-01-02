package moe.dov.telesim.phonecontrol;

import android.telecom.Call;

/**
 * Real InCallService, ownership registry and mute controller; only OS/Binder boundaries are
 * doubled.
 */
public final class RemoteCallMuteLifecycleTests {
    private static int passed;

    public static void main(String[] args) throws Exception {
        isolationLifecycle(false);
        isolationLifecycle(true);
        AppConfig.volumePolicy = "isolate_local";
        try {
            remoteLifecycle();
            ordinaryCallsStayAudible();
            extraNativeCallRestoresOutput();
            destroyRestoresOriginalVolume();
            queuedRefreshCannotRemuteAfterDestroy();
        } finally {
            AppConfig.volumePolicy = "minimum_nonzero_volume";
        }
        dialingWaitsForAnswerBeforeReducingSamsungOutput();
        ordinaryCallsStayAudible();
        routeChangePreservesUserCaptureVolume();
        remoteLifecycle();
        ringingIsNotAnsweredOwnership();
        extraNativeCallRestoresOutput();
        disconnectingRetainsUntilRemoval();
        destroyRestoresOriginalVolume();
        queuedRefreshCannotRemuteAfterDestroy();
        minimumVolumeUsesAnsweredOwnershipAndRestoresOnMediaLoss();
        decodedCallIdentityTriggersMinimumVolume();
        differentDecodedCallCannotLowerVolume();
        endStillUnderWayAtUnbindIsReported();
        liveCallIsNotReportedAsEndedAtUnbind();
        System.out.println("RemoteCallMuteLifecycleTests passed: " + passed + " scenarios");
    }

    private static void isolationLifecycle(boolean outputOnly) {
        AppConfig.volumePolicy = outputOnly ? "output_only" : "isolate_local";
        Object owner = new Object();
        try (Fixture f = new Fixture(Call.STATE_DIALING)) {
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(f.audio.muted == outputOnly, "only sink mute permitted during owned dialing");
            f.call.setStateForTest(Call.STATE_ACTIVE);
            check(f.audio.muted, "answered owned call activates isolation intent");
            f.call.setStateForTest(Call.STATE_DISCONNECTING);
            check(
                    !f.audio.muted && !ShizukuBridgeManager.INSTANCE.watchdog,
                    "mic isolation must not survive in the output-tail window");
        } finally {
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            AppConfig.volumePolicy = "minimum_nonzero_volume";
        }
        passed++;
    }

    private static void decodedCallIdentityTriggersMinimumVolume() {
        ShizukuBridgeManager manager = ShizukuBridgeManager.INSTANCE;
        manager.output =
                new LocalOutputMuteController(
                        manager.platform, LocalOutputMuteController.Strategy.MINIMUM_VOLUME);
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object media = new Object();
            // JSON parsing produces equal text, not the repository's String object.
            RemoteAudioSessionRegistry.setCloud(media, true, new String(f.id.toCharArray()));
            check(
                    f.audio.volume == 1 && manager.output.isVerifiedMinimum(),
                    "ready media with a decoded native call ID must lower Samsung output");
            check(
                    !f.audio.muted && manager.watchdog,
                    "minimum policy must start its watchdog without claiming a mute bit");
            RemoteAudioSessionRegistry.setCloud(media, false, "");
            check(
                    f.audio.volume == 6 && !manager.output.isVerifiedMinimum(),
                    "releasing the exact media owner must restore the original volume");
        } finally {
            manager.output = new LocalOutputMuteController(manager.platform);
        }
        passed++;
    }

    private static void differentDecodedCallCannotLowerVolume() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object media = new Object();
            RemoteAudioSessionRegistry.setCloud(media, true, f.id + "-other-call");
            check(
                    f.audio.volume == 6
                            && !f.audio.muted
                            && !ShizukuBridgeManager.INSTANCE.watchdog,
                    "ready media belonging to a different call must not lower an ordinary call");
            RemoteAudioSessionRegistry.setCloud(media, false, "");
            RemoteAudioSessionRegistry.setCloud(media, true, f.id);
            RemoteAudioSessionRegistry.setCloud(new Object(), false, "");
            check(
                    f.audio.muted,
                    "releasing a different owner must not revoke the actual owner's policy");
            RemoteAudioSessionRegistry.setCloud(media, false, "");
            check(f.audio.volume == 6 && !f.audio.muted, "exact owner release must restore output");
        }
        passed++;
    }

    private static void minimumVolumeUsesAnsweredOwnershipAndRestoresOnMediaLoss() {
        ShizukuBridgeManager manager = ShizukuBridgeManager.INSTANCE;
        manager.output =
                new LocalOutputMuteController(
                        manager.platform, LocalOutputMuteController.Strategy.MINIMUM_VOLUME);
        try (Fixture f = new Fixture(Call.STATE_DIALING)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(
                    f.audio.volume == 6 && !f.audio.muted,
                    "dialing alone must preserve Samsung volume");
            f.call.setStateForTest(Call.STATE_ACTIVE);
            check(
                    f.audio.volume == 1 && !f.audio.muted && manager.output.isVerifiedMinimum(),
                    "answered remote-owned call must lower the actual stream index, not claim"
                            + " mute");
            f.audio.volume = 3;
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            check(
                    f.audio.volume == 6 && !f.audio.muted && !manager.output.isVerifiedMinimum(),
                    "lost remote audio must restore the original index while carrier call remains"
                            + " active");
            check(
                    f.call.getState() == Call.STATE_ACTIVE,
                    "volume restoration must never disconnect the call");
        } finally {
            manager.output = new LocalOutputMuteController(manager.platform);
        }
        passed++;
    }

    private static void dialingWaitsForAnswerBeforeReducingSamsungOutput() {
        try (Fixture f = new Fixture(Call.STATE_DIALING)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(
                    !f.audio.muted && f.audio.volume == 6,
                    "prepared remote audio must not lower Samsung output before the call is"
                            + " answered");
            f.call.setStateForTest(Call.STATE_ACTIVE);
            check(
                    f.audio.muted,
                    "answered remote audio may apply the selected suppression strategy");
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            check(
                    !f.audio.muted && f.audio.volume == 6,
                    "media loss must restore the original output");
        }
        passed++;
    }

    private static void ordinaryCallsStayAudible() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            check(!f.audio.muted, "an ordinary Android call without remote media stays audible");
            check(
                    !ShizukuBridgeManager.INSTANCE.watchdog,
                    "ordinary call must not start mute repair");
        }
        passed++;
    }

    private static void remoteLifecycle() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            check(!f.audio.muted, "pairing or native active state alone must not mute");
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, "");
            check(!f.audio.muted, "PCM without the confirmed Android ID must not mute");
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(
                    f.audio.muted && ShizukuBridgeManager.INSTANCE.watchdog,
                    "ready and owned call must mute using the Shizuku backend");
            f.audio.volume = 2;
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            check(
                    !f.audio.muted && f.audio.volume == 6,
                    "media loss must restore the original output while the carrier call is still"
                            + " active");
            check(!ShizukuBridgeManager.INSTANCE.watchdog, "media loss must stop repair");
            check(
                    f.call.getState() == Call.STATE_ACTIVE,
                    "audio policy must not hang up the carrier call");
        }
        passed++;
    }

    private static void routeChangePreservesUserCaptureVolume() {
        ShizukuBridgeManager manager = ShizukuBridgeManager.INSTANCE;
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            manager.output =
                    new LocalOutputMuteController(
                            f.audio, LocalOutputMuteController.Strategy.PRESERVE_VOLUME);
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            f.audio.volume = 9;
            f.service.onCallAudioStateChanged(null);
            check(
                    f.audio.volume == 9 && !f.audio.muted,
                    "route reassertion must respect preserve-volume instead of globally muting");
            f.call.setStateForTest(Call.STATE_DISCONNECTING);
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            check(f.audio.volume == 9, "teardown hold must not turn preserve into suppression");
            f.service.onCallRemoved(f.call);
            check(f.audio.volume == 9 && !f.audio.muted, "manual capture volume survives hangup");
        } finally {
            manager.output = new LocalOutputMuteController(manager.platform);
        }
        passed++;
    }

    private static void ringingIsNotAnsweredOwnership() {
        try (Fixture f = new Fixture(Call.STATE_RINGING)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(!f.audio.muted, "preparing incoming cloud PCM must not claim an unanswered call");
            f.call.answer(0);
            check(f.audio.muted, "answer state must activate remote output mute");
            f.call.disconnect();
            check(f.audio.muted, "confirmed teardown retains previous output policy briefly");
            f.service.onCallRemoved(f.call);
            check(!f.audio.muted, "native removal restores output immediately");
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
        }
        passed++;
    }

    private static void extraNativeCallRestoresOutput() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(f.audio.muted, "remote call should initially mute");
            Call ordinary = new Call(Call.STATE_RINGING);
            f.service.onCallAdded(ordinary);
            check(!f.audio.muted, "global stream mute must not silence a second ordinary call");
            f.service.onCallRemoved(ordinary);
            check(f.audio.muted, "remaining unique remote call may resume mute");
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
        }
        passed++;
    }

    private static void disconnectingRetainsUntilRemoval() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(f.audio.muted, "remote call should initially mute");
            f.call.setStateForTest(Call.STATE_DISCONNECTING);
            check(f.audio.muted, "disconnecting retains only its previously owned output policy");
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
            check(
                    f.audio.muted,
                    "PCM release during confirmed teardown must not briefly leak audio");
            f.service.onCallRemoved(f.call);
            check(!f.audio.muted && f.audio.volume == 6, "removal restores original volume");
        }
        passed++;
    }

    private static void destroyRestoresOriginalVolume() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(f.audio.muted, "remote call should initially mute");
            f.audio.volume = 1;
            f.destroy();
            check(
                    !f.audio.muted && f.audio.volume == 6,
                    "InCallService destruction must restore the original output");
            RemoteAudioSessionRegistry.setCloud(owner, false, "");
        }
        passed++;
    }

    private static void queuedRefreshCannotRemuteAfterDestroy() {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            Object owner = new Object();
            RemoteAudioSessionRegistry.setCloud(owner, true, f.id);
            check(f.audio.muted, "remote call should initially mute");
            android.os.Handler.deferForTest = true;
            try {
                TeleSIMInCallService.refreshAudioPolicy();
                f.destroy();
                android.os.Handler.runPendingForTest();
                check(
                        !f.audio.muted,
                        "queued policy refresh must not re-mute after service destruction restored"
                                + " output");
            } finally {
                android.os.Handler.deferForTest = false;
                RemoteAudioSessionRegistry.setCloud(owner, false, "");
            }
        }
        passed++;
    }

    private static void endStillUnderWayAtUnbindIsReported() throws Exception {
        try (Fixture f = new Fixture(Call.STATE_RINGING)) {
            check("incoming".equals(f.nextReport()), "a ringing call is reported");
            Runnable late = f.call.postStateForTest(Call.STATE_DISCONNECTED);
            f.service.onUnbind(null);
            f.destroy();
            late.run();
            check("ended".equals(f.nextReport()), "the end is reported although we were let go");
            check(f.nextReport() == null, "the end is reported once");
            check(CallRepository.ended(f.id), "the call is known to be over");
        }
        passed++;
    }

    private static void liveCallIsNotReportedAsEndedAtUnbind() throws Exception {
        try (Fixture f = new Fixture(Call.STATE_ACTIVE)) {
            check("active".equals(f.nextReport()), "an answered call is reported");
            f.service.onUnbind(null);
            // What Android does to every live call once we are unbound.
            f.call.setStateForTest(Call.STATE_DISCONNECTED);
            f.destroy();
            check(f.nextReport() == null, "a call that goes on without us has not ended");
            check(!CallRepository.ended(f.id), "its end was never seen");
        }
        passed++;
    }

    private static final class Fixture implements AutoCloseable {
        final TeleSIMInCallService service = new TeleSIMInCallService();
        final ShizukuBridgeManager.Platform audio = ShizukuBridgeManager.INSTANCE.platform;
        final Call call;
        final String id;
        boolean destroyed;

        Fixture(int state) {
            RemoteAudioSessionRegistry.resetForTests();
            audio.muted = false;
            audio.volume = 6;
            call = new Call(state);
            service.onCallAdded(call);
            id = CallRepository.id(call);
        }

        /** The state in this call's next report to the server, or null when none comes. */
        String nextReport() throws InterruptedException {
            while (true) {
                var event =
                        StandaloneAgentGateway.SENT.poll(
                                300, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (event == null) return null;
                if (id.equals(event.getString("call_id"))) return event.getString("state");
            }
        }

        public void close() {
            if (!destroyed) service.onCallRemoved(call);
            else CallRepository.remove(call);
            if (!destroyed) destroy();
            RemoteAudioSessionRegistry.resetForTests();
        }

        void destroy() {
            service.onDestroy();
            destroyed = true;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
