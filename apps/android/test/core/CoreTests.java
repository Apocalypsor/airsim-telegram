package com.airsim.phonecontrol;

import android.content.Context;
import android.content.pm.PackageInfo;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Policies and small state machines that need no Android service. */
public final class CoreTests {
    public static void main(String[] args) throws Exception {
        appVersion();
        crashReports();
        redaction();
        muteRetriesUntilItWorksOrIsReplaced();
        statusPollerSurvivesFailures();
        muteIntentSurvivesReconnection();
        bridgeStatusFollowsItsProcess();
        failedBridgeStartCanBeRetried();
        staleBridgeProcesses();
        bridgeWaitsForIdle();
        permissions();
        recentSMSIDsAreBounded();
        smsConfirmations();
        telecom();
        commands();
        retries();
        dialerRole();
        logPresentation();
        System.out.println("CoreTests passed");
    }

    private static void appVersion() {
        Context context = new Context();
        PackageInfo info = new PackageInfo();
        info.versionName = "1.2.3";
        info.versionCode = 456;
        context.getPackageManager().info = info;
        equal("1.2.3 (456)", AppInformation.version(context));
        // Shizuku restarts the privileged service when this number changes.
        equal(456, AppInformation.privilegedServiceVersion(context));
        info.versionCode = 0;
        check(AppInformation.privilegedServiceVersion(context) > 9, "missing version code");
        info.versionCode = 456;
        info.versionName = null;
        equal("未知版本 (456)", AppInformation.version(context));
        context.getPackageManager().info = null;
        equal("未知版本", AppInformation.version(context));
    }

    private static void crashReports() throws Exception {
        String report =
                CrashReportFormatter.format(
                        "0.9.6",
                        "moe.dov.airsimtelegram",
                        "samsung",
                        "SM-F766U",
                        35,
                        "main",
                        new RuntimeException(
                                "number=+8613800000000 token=private-value " + "x".repeat(80_000)));
        contains(report, "RuntimeException");
        contains(report, "[truncated]");
        check(report.length() <= CrashReportFormatter.MAX_REPORT_CHARS, "bounded report");
        check(
                !report.contains("13800000000") && !report.contains("private-value"),
                "sanitized report");

        var directory = java.nio.file.Files.createTempDirectory("airsim-crash-test").toFile();
        CrashReportStore.write(directory, report);
        check(CrashReportStore.hasReport(directory), "stored");
        equal(report, CrashReportStore.read(directory));
        CrashReportStore.clear(directory);
        check(!CrashReportStore.hasReport(directory), "cleared");
        check(directory.delete(), "nothing left behind");

        equal("", CrashReportSharePayload.compose("", "debug line"));
        String shared =
                CrashReportSharePayload.compose(
                        report, "number=+8613800000000 " + "d".repeat(80_000));
        check(shared.length() <= CrashReportSharePayload.MAX_SHARE_CHARS, "bounded share");
        check(!shared.contains("13800000000"), "sanitized share");
    }

    private static void redaction() {
        String log =
                DebugRedactor.sanitize(
                        "Authorization: Bearer very-secret token=private-value"
                                + " number=+8613800138000 endpoint=10.177.99.25:7575");
        check(
                !log.contains("very-secret")
                        && !log.contains("private-value")
                        && !log.contains("13800138000"),
                log);
        contains(log, "10.177.99.25:7575");
    }

    private static final class Queue implements MuteRequestRetrier.Scheduler {
        final ArrayDeque<Runnable> now = new ArrayDeque<>(), later = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            now.add(task);
        }

        @Override
        public void schedule(Runnable task, long delayMillis) {
            later.add(task);
        }
    }

    private static void muteRetriesUntilItWorksOrIsReplaced() {
        Queue queue = new Queue();
        AtomicInteger calls = new AtomicInteger();
        List<String> results = new ArrayList<>();
        MuteRequestRetrier retrier =
                new MuteRequestRetrier(
                        queue,
                        muted -> {
                            if (calls.incrementAndGet() <= 3)
                                throw new IllegalStateException("Shizuku is restarting");
                        },
                        (muted, error) -> results.add(error == null ? "done" : "failed"));
        retrier.request(true);
        queue.now.remove().run();
        for (int i = 0; i < 3; i++) queue.later.remove().run();
        equal(4, calls.get());
        equal(List.of("failed", "done"), results);

        List<Boolean> applied = new ArrayList<>();
        MuteRequestRetrier replaced =
                new MuteRequestRetrier(
                        queue,
                        muted -> {
                            applied.add(muted);
                            if (muted) throw new IllegalStateException("mute failed");
                        },
                        (muted, error) -> {});
        replaced.request(true);
        queue.now.remove().run();
        replaced.request(false);
        queue.now.remove().run();
        queue.later.remove().run();
        equal(List.of(true, false), applied);
    }

    private static void statusPollerSurvivesFailures() {
        Runnable[] scheduled = new Runnable[1];
        AtomicInteger reads = new AtomicInteger(), renders = new AtomicInteger();
        List<Boolean> shown = new ArrayList<>();
        LiveStatusPoller poller =
                new LiveStatusPoller(
                        () -> {
                            if (reads.incrementAndGet() == 1)
                                throw new IllegalStateException("status unavailable");
                            return reads.get() > 3;
                        },
                        value -> {
                            if (renders.incrementAndGet() == 1)
                                throw new IllegalStateException("view unavailable");
                            shown.add(value);
                        },
                        new LiveStatusPoller.Scheduler() {
                            @Override
                            public void postDelayed(Runnable task, long delayMillis) {
                                scheduled[0] = task;
                            }

                            @Override
                            public void removeCallbacks(Runnable task) {
                                if (scheduled[0] == task) scheduled[0] = null;
                            }
                        },
                        1_000);
        poller.start(); // failed read
        scheduled[0].run(); // failed render
        scheduled[0].run();
        scheduled[0].run();
        equal(List.of(false, true), shown);
        Runnable late = scheduled[0];
        poller.stop();
        check(scheduled[0] == null, "a hidden page must not poll");
        late.run();
        equal(List.of(false, true), shown);
    }

    private static final class FakeTransport implements PrivilegedBridgeCoordinator.Transport {
        final List<String> calls = new ArrayList<>();
        boolean running = true, startFails, statusFails;

        @Override
        public String startBridge() throws Exception {
            calls.add("start");
            if (startFails) throw new IOException("start failed");
            return status();
        }

        @Override
        public String status() throws Exception {
            if (statusFails) throw new IOException("status failed");
            return "uid=2000 pcm=" + (running ? "running" : "stopped") + " local_output=normal";
        }

        @Override
        public String setLocalOutputMuted(boolean muted, String policy) {
            calls.add("mute=" + muted);
            return "local_output_muted verified=true";
        }
    }

    private static void muteIntentSurvivesReconnection() throws Exception {
        FakeTransport transport = new FakeTransport();
        PrivilegedBridgeCoordinator coordinator = new PrivilegedBridgeCoordinator();
        coordinator.setLocalOutputMuted(true);
        coordinator.connect(transport);
        equal(List.of("start", "mute=true"), transport.calls);
        check(coordinator.bridgeRunning(), "the mute answer must not hide a running bridge");
        coordinator.setLocalOutputMuted(false);
        coordinator.disconnect();
        coordinator.setLocalOutputMuted(true);
        equal(List.of("start", "mute=true", "mute=false"), transport.calls);
    }

    private static void bridgeStatusFollowsItsProcess() throws Exception {
        check(PCMBridgeStatus.isRunning("uid=2000 pcm=running local_output=normal"), "running");
        for (String other :
                new String[] {"uid=2000 pcm=stopped", "uid=2000 pcm=runningish", null}) {
            check(!PCMBridgeStatus.isRunning(other), "not running: " + other);
        }
        FakeTransport transport = new FakeTransport();
        PrivilegedBridgeCoordinator coordinator = new PrivilegedBridgeCoordinator();
        coordinator.connect(transport);
        for (boolean running : new boolean[] {true, false, true}) {
            transport.running = running;
            coordinator.refreshStatus();
            equal(running, coordinator.bridgeRunning());
        }
        coordinator.disconnect();
        check(!coordinator.bridgeRunning(), "disconnected");
    }

    private static void failedBridgeStartCanBeRetried() throws Exception {
        FakeTransport transport = new FakeTransport();
        PrivilegedBridgeCoordinator coordinator = new PrivilegedBridgeCoordinator();
        transport.startFails = true;
        fails(IOException.class, () -> coordinator.connect(transport));
        check(
                coordinator.connected() && !coordinator.bridgeRunning(),
                "a failed start keeps the permission channel");
        long generation = coordinator.connectionGeneration();
        transport.startFails = false;
        coordinator.startBridge();
        check(
                coordinator.bridgeRunning() && generation == coordinator.connectionGeneration(),
                "retry on the same channel");
        transport.statusFails = true;
        fails(IOException.class, coordinator::refreshStatus);
        check(
                coordinator.connected() && !coordinator.bridgeRunning(),
                "an unknown status is not running");
        coordinator.disconnect();
        fails(IOException.class, coordinator::startBridge);
    }

    private static boolean stale(int pid, String main, String port, String apk) {
        String command =
                String.join(
                        "\0",
                        "/system/bin/app_process",
                        "/system/bin",
                        main,
                        "--listen-host",
                        "127.0.0.1",
                        "--listen-port",
                        port,
                        "");
        return PhoneAudioBridgeProcessPolicy.isStaleBridge(
                pid,
                27_671,
                command,
                "CLASSPATH=/data/app/~~x/" + apk + "-y/base.apk\0",
                "moe.dov.airsimtelegram");
    }

    private static void staleBridgeProcesses() {
        String bridge = "com.airsim.bridge.PhoneAudioBridge", app = "moe.dov.airsimtelegram";
        check(stale(11_414, bridge, "7580", app), "our old bridge");
        check(!stale(27_671, bridge, "7580", app), "the live bridge");
        check(!stale(11_415, "com.example.UnrelatedService", "7580", app), "another program");
        check(!stale(11_416, bridge, "7581", app), "another port");
        check(
                !stale(11_417, bridge, "7580", "com.airsim.phonecontrol"),
                "the original AirSIM next to this app");
    }

    private static void bridgeWaitsForIdle() {
        var window = new PhoneAudioBridgeProcessPolicy.IdleWindow();
        check(
                !window.canRelease(true, true, 0) && !window.canRelease(true, true, 399),
                "too early");
        check(!window.canRelease(false, true, 400), "carrier call active or unknown");
        check(
                !window.canRelease(true, true, 800) && !window.canRelease(true, false, 1200),
                "PCM still connected");
        check(
                !window.canRelease(true, true, 1600) && window.canRelease(true, true, 2000),
                "quiet for 400 ms");
    }

    private static void permissions() {
        String prefix = "android.permission.";
        equal(
                List.of(
                        prefix + "CALL_PHONE",
                        prefix + "SEND_SMS",
                        prefix + "RECEIVE_SMS",
                        prefix + "READ_PHONE_STATE",
                        prefix + "READ_PHONE_NUMBERS",
                        prefix + "POST_NOTIFICATIONS"),
                List.of(
                        RuntimePermissionPolicy.missingPermissions(
                                36, false, false, false, false, false, false)));
        equal(
                List.of(),
                List.of(
                        RuntimePermissionPolicy.missingPermissions(
                                36, true, true, true, true, true, true)));
        equal(
                List.of(),
                List.of(
                        RuntimePermissionPolicy.missingPermissions(
                                32, true, true, true, true, true, false)));
        equal(
                List.of(prefix + "READ_SMS"),
                List.of(RuntimePermissionPolicy.optionalInboxPermissions(false, false)));
        equal(0, RuntimePermissionPolicy.optionalInboxPermissions(true, false).length);
        equal(0, RuntimePermissionPolicy.optionalInboxPermissions(false, true).length);
    }

    private static void recentSMSIDsAreBounded() throws Exception {
        SMSRecentDeliveryIDs recent = new SMSRecentDeliveryIDs(List.of("first"));
        check(recent.contains("first"), "restored");
        for (int i = 0; i < 512; i++) recent.remember("later-" + i);
        check(
                !recent.contains("first") && recent.contains("later-511"),
                "the oldest is forgotten first");
        equal(1_000L, SMSDeliveryIdentity.providerTimestamp(1_000, 1_100));
        equal(1_100L, SMSDeliveryIdentity.providerTimestamp(0, 1_100));
        check(
                !SMSDeliveryIdentity.id("10086", "text", 1)
                        .equals(SMSDeliveryIdentity.id("10086", "text", 2)),
                "the same text sent twice is two messages");
    }

    private static void smsConfirmations() throws Exception {
        check(SMSPayloadPolicy.validDestination("+86 13800138000"), "number");
        check(!SMSPayloadPolicy.validDestination("tel:13800138000"), "not a number");
        check(SMSPayloadPolicy.validBody("测试短信") && !SMSPayloadPolicy.validBody("   \n"), "body");
        SMSConfirmation two = new SMSConfirmation(2);
        two.record(0, -1);
        two.record(0, -1);
        check(
                !two.await(1).complete() && two.await(1).confirmedSegments() == 1,
                "a repeated callback counts once");
        two.record(1, -1);
        check(two.await(1).success() && two.await(1).confirmedSegments() == 2, "all segments");
        for (int code : new int[] {2, 0}) {
            SMSConfirmation failed = new SMSConfirmation(2);
            failed.record(0, code);
            check(
                    failed.await(1).complete() && !failed.await(1).success(),
                    "one failed segment fails the SMS");
            equal(code, failed.await(1).errorCode());
        }
    }

    private static void telecom() throws Exception {
        String[] states = {
            "unknown", "dialing", "incoming", "held", "active", "unknown", "unknown", "ended"
        };
        for (int i = 0; i < states.length; i++) equal(states[i], TelecomStateMapper.toWireState(i));
        equal("", TelecomInvocation.run(Runnable::run, () -> {}, 1_000));
        contains(
                TelecomInvocation.run(
                        Runnable::run,
                        () -> {
                            throw new SecurityException("CALL_PHONE required");
                        },
                        1_000),
                "SecurityException: CALL_PHONE required");
        CallEventDeduplicator events = new CallEventDeduplicator();
        check(events.shouldSend("call-1", "incoming", "incoming", "+86138"), "first");
        check(!events.shouldSend("call-1", "incoming", "incoming", "+86138"), "repeated callback");
        check(events.shouldSend("call-1", "incoming", "active", "+86138"), "state change");
        events.remove("call-1");
        check(events.shouldSend("call-1", "incoming", "incoming", "+86138"), "after removal");
        check(
                PrivilegedBridgeProtocol.supportsUid(2000)
                        && PrivilegedBridgeProtocol.supportsUid(0)
                        && !PrivilegedBridgeProtocol.supportsUid(10123),
                "only shell and root");
    }

    private static void commands() {
        List<String> ran = new ArrayList<>();
        var call = new AgentCommand("1", "dial", "", "10086");
        var sms = new AgentCommand("2", "send_sms", "", "10086", "你好", "");
        for (var command : new AgentCommand[] {call, sms, new AgentCommand("3", "wipe", "", "")}) {
            var result =
                    AgentCommandDispatcher.execute(
                            command,
                            false,
                            value -> {
                                ran.add(value.action);
                                return AgentCommandDispatcher.Result.success(0);
                            },
                            value -> {
                                ran.add(value.action);
                                return AgentCommandDispatcher.Result.success(2);
                            });
            equal(command == sms, result.success());
        }
        equal(List.of("send_sms"), ran);
        check(
                AgentCommandDispatcher.execute(
                                call,
                                true,
                                value -> AgentCommandDispatcher.Result.success(0),
                                value -> {
                                    throw new AssertionError("a call is not an SMS");
                                })
                        .success(),
                "the dialer role allows calls");
    }

    private static void retries() {
        Throwable broken = new RelayHTTPException(500, "broken"),
                offline = new IOException("offline");
        equal(15_000L, RelayRetryPolicy.delayMillis(1, broken));
        equal(30_000L, RelayRetryPolicy.delayMillis(2, new RelayHTTPException(429, "busy")));
        equal(300_000L, RelayRetryPolicy.delayMillis(100, broken));
        equal(1_000L, RelayRetryPolicy.delayMillis(1, offline));
        equal(2_000L, RelayRetryPolicy.delayMillis(2, offline));
        equal(15_000L, RelayRetryPolicy.delayMillis(100, offline));
        check(CommandPollingPolicy.shouldPoll(false, 0, 1_000), "first poll");
        check(!CommandPollingPolicy.shouldPoll(false, 1_000, 10_000), "too soon");
        check(CommandPollingPolicy.shouldPoll(false, 1_000, 16_000), "due");
        check(!CommandPollingPolicy.shouldPoll(true, 1_000, 16_000), "the socket is enough");
        check(CommandPollingPolicy.shouldPoll(false, 16_000, 1_000), "the clock went back");
    }

    private static void dialerRole() throws Exception {
        equal(DialerRoleSetupPolicy.Action.COMPLETE, DialerRoleSetupPolicy.initial(true, false));
        equal(DialerRoleSetupPolicy.Action.SHIZUKU, DialerRoleSetupPolicy.initial(false, true));
        equal(
                DialerRoleSetupPolicy.Action.SYSTEM_ROLE,
                DialerRoleSetupPolicy.initial(false, false));
        equal(
                DialerRoleSetupPolicy.Action.COMPLETE,
                DialerRoleSetupPolicy.afterSystemRequest(true, false));
        equal(
                DialerRoleSetupPolicy.Action.SHIZUKU,
                DialerRoleSetupPolicy.afterSystemRequest(false, true));
        equal(
                DialerRoleSetupPolicy.Action.SETTINGS,
                DialerRoleSetupPolicy.afterSystemRequest(false, false));
        equal(
                DialerRoleSetupPolicy.Action.COMPLETE,
                DialerRoleSetupPolicy.afterPrivilegedAttempt(true));
        equal(
                DialerRoleSetupPolicy.Action.SETTINGS,
                DialerRoleSetupPolicy.afterPrivilegedAttempt(false));

        String app = "moe.dov.airsimtelegram";
        check(
                PrivilegedBridgeProtocol.isDialerRoleHolder(
                        "com.android.contacts\n" + app + "\n", app),
                "holder");
        check(
                !PrivilegedBridgeProtocol.isDialerRoleHolder(app + ".debug\n", app),
                "another package");
        fails(
                IllegalArgumentException.class,
                () -> PrivilegedBridgeProtocol.dialerRoleGrantCommand("com.airsim;id"));
    }

    private static void logPresentation() {
        equal(
                "3 PCM ready\n1 PCM started",
                MainScreenPresentation.recentLogLines(
                        "1 PCM started\n2 SMS\n3 PCM ready", "PCM", 2));
        equal(
                "shizuku_dead\npcm_failed",
                MainScreenPresentation.recentMatchingLogLines(
                        "sms ok\npcm_failed\nshizuku_dead", 3, "pcm", "shizuku"));
        equal(
                "已绑定 Telegram 机器人",
                MainScreenPresentation.activitySummary("standalone_pairing_saved"));
        equal(
                "unrecognized",
                MainScreenPresentation.activitySummary("unrecognized internal entry"));
        String line =
                "2026-10-07T10:11:12Z ERROR [pool-1] call_event_failed"
                        + " error=SocketTimeoutException";
        equal("2026-10-07T10:11:12Z · ERROR · [pool-1]", MainScreenPresentation.logMetadata(line));
        equal(
                "call_event_failed error=SocketTimeoutException",
                MainScreenPresentation.eventBody(line));
        check(MainScreenPresentation.isErrorLog(line), "error line");
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void fails(Class<? extends Exception> type, Action action) throws Exception {
        try {
            action.run();
        } catch (Exception error) {
            check(type.isInstance(error), String.valueOf(error));
            return;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void contains(String value, String expected) {
        check(value.contains(expected), value + " misses " + expected);
    }

    private static void equal(Object expected, Object actual) {
        check(expected.equals(actual), expected + " != " + actual);
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
