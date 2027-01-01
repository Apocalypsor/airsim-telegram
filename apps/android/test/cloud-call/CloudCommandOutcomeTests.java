package moe.dov.telesim.phonecontrol;

import static moe.dov.telesim.phonecontrol.CloudCallManagerTests.check;
import static moe.dov.telesim.phonecontrol.CloudCallManagerTests.field;
import static moe.dov.telesim.phonecontrol.CloudCallManagerTests.set;

import android.os.Handler;
import android.telecom.Call;

import moe.dov.telesim.phonecontrol.CloudCallManagerTests.Fixture;
import moe.dov.telesim.phonecontrol.CloudCallManagerTests.GatewayFixture;
import moe.dov.telesim.phonecontrol.CloudCallManagerTests.QueuedExecutor;

import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** The server acts on these answers: each one may claim only what the phone knows. */
public final class CloudCommandOutcomeTests {
    public static void main(String[] args) throws Exception {
        hangupFindsTheCallAfterItsMediaSessionWasReleased();
        hangupRightAfterDialWaitsForTelecom();
        timedOutDialIsUnknownAndCanBeHungUp();
        refusedDialLeavesNoIdentity();
        lostSightOfACallIsNotItsEnd();
        answerTellsAHandPickupFromItsOwn();
        hangupLeavesAHandPickupAlone();
        onceCommandsDoNotRunAgainInANewProcess();
        nothingRunsWithoutTheJournal();
        slowSMSBlocksNoHangupAndRunsOnce();
        mediaReaderDoesNotWaitForCommands();
        System.out.println("CloudCommandOutcomeTests passed");
        System.exit(0); // The real manager keeps its worker threads.
    }

    /** One phone whose dialled call appears when {@code onPlace} says so. */
    private static final class Phone implements AutoCloseable {
        final android.content.Context context = CloudCallManagerTests.context();
        final Call call = new Call(Call.STATE_DIALING, 1, "5550100");
        final Fixture fixture = new Fixture("");
        final GatewayFixture gateway;
        int dials;
        Runnable onPlace = () -> CallRepository.add(call);
        final JSONObject identity =
                new JSONObject()
                        .put("call_id", "dialled")
                        .put("call_uuid", "22222222-2222-4222-8222-222222222222")
                        .put("generation", 1)
                        .put("call_secret", "synthetic-secret")
                        .put("relay_url", "https://example.invalid");

        Phone() throws Exception {
            context.setSystemService(
                    android.telecom.TelecomManager.class,
                    new android.telecom.TelecomManager() {
                        @Override
                        public void placeCall(android.net.Uri number, android.os.Bundle extras) {
                            dials++;
                            onPlace.run();
                        }
                    });
            set(fixture.manager, "sessions", new QueuedExecutor());
            gateway = new GatewayFixture(fixture, context);
        }

        JSONObject run(JSONObject command) throws Exception {
            return gateway.gateway.executeCloudCommand(command);
        }

        JSONObject dial() throws Exception {
            return command("dial").put("number", "5550100").put("call", identity);
        }

        String hangup() throws Exception {
            return outcome(run(control("end", identity)));
        }

        @Override
        public void close() throws Exception {
            CallRepository.remove(call);
            gateway.close();
            fixture.close();
        }
    }

    private static JSONObject command(String type) throws Exception {
        return new JSONObject().put("command_id", UUID.randomUUID().toString()).put("type", type);
    }

    private static JSONObject control(String action, JSONObject call) throws Exception {
        return command("call_control").put("action", action).put("call", call);
    }

    private static JSONObject incoming() throws Exception {
        return new JSONObject()
                .put("call_id", "new-cloud-call")
                .put("call_uuid", "11111111-1111-4111-8111-111111111111")
                .put("generation", 1);
    }

    private static String outcome(JSONObject result) {
        return "completed".equals(result.optString("status")) ? "ok" : result.optString("error");
    }

    private static void expect(String expected, String actual, String reason) {
        check(expected.equals(actual), reason + ": expected " + expected + ", got " + actual);
    }

    private static void hangupFindsTheCallAfterItsMediaSessionWasReleased() throws Exception {
        try (var phone = new Phone()) {
            phone.onPlace = () -> {};
            expect("ok", outcome(phone.run(phone.dial())), "dial");
            Object session = phone.fixture.active();
            StandaloneWebSocket.next =
                    () -> {
                        throw new RelayHTTPException(404, "unknown call");
                    };
            ((Runnable) session).run();
            check(phone.fixture.active() == null, "the refused media session is released");
            CallRepository.add(phone.call);
            expect("ok", phone.hangup(), "a live call outlives its media session");
            check(phone.call.getState() == Call.STATE_DISCONNECTED, "really hung up");
            CallRepository.remove(phone.call);
            expect("call_ended", phone.hangup(), "a finished call is proof");
            for (String key : new String[] {"call_id", "call_uuid", "generation"}) {
                var other =
                        new JSONObject(phone.identity.toString())
                                .put(key, key.equals("generation") ? 2 : "other");
                expect(
                        "call_mismatch",
                        outcome(phone.run(control("end", other))),
                        "another " + key + " is unknown");
            }
        } finally {
            StandaloneWebSocket.next = null;
        }
    }

    private static void hangupRightAfterDialWaitsForTelecom() throws Exception {
        try (var phone = new Phone()) {
            phone.onPlace = () -> {};
            expect("ok", outcome(phone.run(phone.dial())), "dial");
            set(phone.fixture.manager, "linkWaitMillis", 100L);
            var early = control("end", phone.identity);
            expect(
                    "call_mismatch",
                    outcome(phone.run(early)),
                    "a call not linked yet is never called ended");
            set(phone.fixture.manager, "linkWaitMillis", 5_000L);
            CompletableFuture.runAsync(
                    () -> CallRepository.add(phone.call),
                    CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS));
            expect(
                    "ok",
                    outcome(phone.run(early)),
                    "the same hang-up finds the call once it appears");
            check(phone.call.getState() == Call.STATE_DISCONNECTED, "really hung up");
        }
    }

    private static void timedOutDialIsUnknownAndCanBeHungUp() throws Exception {
        try (var phone = new Phone()) {
            var mainThread = new java.util.ArrayDeque<Runnable>();
            Handler.runner = mainThread::add;
            var dial = phone.dial();
            try {
                expect(
                        "result_unknown",
                        outcome(phone.run(dial)),
                        "the main thread may still place the call");
            } finally {
                Handler.runner = Runnable::run;
            }
            check(phone.dials == 0 && mainThread.size() == 1, "not placed yet");
            set(phone.fixture.manager, "linkWaitMillis", 100L);
            expect("call_mismatch", phone.hangup(), "no call to hang up yet");
            mainThread.remove().run();
            expect("ok", phone.hangup(), "the late call is found");
            check(phone.call.getState() == Call.STATE_DISCONNECTED, "really hung up");
            expect("result_unknown", outcome(phone.run(dial)), "repeat");
            check(phone.dials == 1, "a repeat never dials again");
        }
    }

    private static void refusedDialLeavesNoIdentity() throws Exception {
        try (var phone = new Phone()) {
            phone.onPlace =
                    () -> {
                        throw new SecurityException("synthetic");
                    };
            expect(
                    "SecurityException: synthetic",
                    outcome(phone.run(phone.dial())),
                    "the reason is kept");
            CallRepository.add(phone.call); // Dialled by hand afterwards, same number.
            expect("call_mismatch", phone.hangup(), "a later call by hand is not ours");
            check(phone.call.getState() == Call.STATE_DIALING, "the call by hand goes on");
        }
    }

    private static void lostSightOfACallIsNotItsEnd() throws Exception {
        try (var phone = new Phone()) {
            expect("ok", outcome(phone.run(phone.dial())), "dial");
            CallRepository.stopObserving();
            phone.call.setStateForTest(
                    Call.STATE_DISCONNECTED); // What Android does while unbinding.
            expect("call_mismatch", phone.hangup(), "reported as disconnected by the unbind only");
            CallRepository.remove(phone.call);
            expect("call_mismatch", phone.hangup(), "removed by the unbind only");
        }
    }

    private static void answerTellsAHandPickupFromItsOwn() throws Exception {
        for (int state : new int[] {Call.STATE_ACTIVE, Call.STATE_HOLDING}) {
            var call = new Call(Call.STATE_RINGING, 0, "5550100");
            try (var f = new Fixture(CallRepository.add(call));
                    var g = new GatewayFixture(f)) {
                set(f.descriptor, "direction", "incoming");
                call.setStateForTest(state);
                var answer = control("answer", incoming());
                expect(
                        "answered_on_phone",
                        outcome(g.gateway.executeCloudCommand(answer)),
                        "picked up by hand");
                expect(
                        "answered_on_phone",
                        outcome(g.gateway.executeCloudCommand(answer)),
                        "repeat");
            } finally {
                CallRepository.remove(call);
            }
        }
        int[] answers = {0};
        var call =
                new Call(Call.STATE_RINGING, 0, "5550100") {
                    @Override
                    public void answer(int video) {
                        answers[0]++;
                        throw new IllegalStateException("outcome lost");
                    }
                };
        try (var f = new Fixture(CallRepository.add(call));
                var g = new GatewayFixture(f)) {
            set(f.descriptor, "direction", "incoming");
            check(
                    !"ok"
                            .equals(
                                    outcome(
                                            g.gateway.executeCloudCommand(
                                                    control("answer", incoming())))),
                    "uncertain");
            call.setStateForTest(Call.STATE_ACTIVE);
            expect(
                    "ok",
                    outcome(g.gateway.executeCloudCommand(control("answer", incoming()))),
                    "a new ID confirms the answer dispatched under another one");
            check(answers[0] == 1, "without answering again");
        } finally {
            CallRepository.remove(call);
        }
    }

    private static void hangupLeavesAHandPickupAlone() throws Exception {
        for (String action : new String[] {"end", "reject"}) {
            for (int state : new int[] {Call.STATE_ACTIVE, Call.STATE_HOLDING}) {
                var call = new Call(state, 0, "5550100");
                try (var f = new Fixture(CallRepository.add(call));
                        var g = new GatewayFixture(f)) {
                    set(f.descriptor, "direction", "incoming");
                    expect(
                            "answered_on_phone",
                            outcome(g.gateway.executeCloudCommand(control(action, incoming()))),
                            action);
                    check(call.getState() == state, action + " must not cut somebody off");
                } finally {
                    CallRepository.remove(call);
                }
            }
            // Picked up between our check and the main thread's turn.
            var raced = new Call(Call.STATE_RINGING, 0, "5550100");
            try (var f = new Fixture(CallRepository.add(raced));
                    var g = new GatewayFixture(f)) {
                set(f.descriptor, "direction", "incoming");
                Handler.runner =
                        task -> {
                            raced.setStateForTest(Call.STATE_ACTIVE);
                            task.run();
                        };
                expect(
                        "answered_on_phone",
                        outcome(g.gateway.executeCloudCommand(control(action, incoming()))),
                        "race");
                check(raced.getState() == Call.STATE_ACTIVE, "the race must not cut somebody off");
            } finally {
                Handler.runner = Runnable::run;
                CallRepository.remove(raced);
            }

            var ringing = new Call(Call.STATE_RINGING, 0, "5550100");
            try (var f = new Fixture(CallRepository.add(ringing));
                    var g = new GatewayFixture(f)) {
                set(f.descriptor, "direction", "incoming");
                expect(
                        "ok",
                        outcome(g.gateway.executeCloudCommand(control(action, incoming()))),
                        "ringing " + action);
                check(
                        ringing.getState() == Call.STATE_DISCONNECTED,
                        "a ringing call is still refused");
            } finally {
                CallRepository.remove(ringing);
            }

            var ours = new Call(Call.STATE_RINGING, 0, "5550100");
            try (var f = new Fixture(CallRepository.add(ours));
                    var g = new GatewayFixture(f)) {
                set(f.descriptor, "direction", "incoming");
                expect(
                        "ok",
                        outcome(g.gateway.executeCloudCommand(control("answer", incoming()))),
                        "cloud answer");
                expect(
                        "ok",
                        outcome(g.gateway.executeCloudCommand(control(action, incoming()))),
                        "our call " + action);
                check(
                        ours.getState() == Call.STATE_DISCONNECTED,
                        "a call we answered is still ended");
            } finally {
                CallRepository.remove(ours);
            }
        }
    }

    private static android.content.Context smsContext() throws Exception {
        var context = CloudCallManagerTests.context();
        context.grant("android.permission.SEND_SMS");
        context.getPackageManager().features.add("android.hardware.telephony");
        var phone = new android.telephony.TelephonyManager();
        phone.smsCapable = phone.deviceSmsCapable = true;
        context.setSystemService(android.telephony.TelephonyManager.class, phone);
        return context;
    }

    private static JSONObject sms() throws Exception {
        return command("send_sms").put("number", "10086").put("message", "synthetic");
    }

    private static void onceCommandsDoNotRunAgainInANewProcess() throws Exception {
        int[] sent = {0};
        SMSCommandExecutor.setRootSender((number, body, sim) -> {
            sent[0]++;
            return "ok:1";
        });
        var context = smsContext();
        var sms = sms().put("expires_at", java.time.Instant.now().plusSeconds(60).toString());
        try (var f = new Fixture("")) {
            try (var g = new GatewayFixture(f, context)) {
                expect("ok", outcome(g.gateway.executeCloudCommand(sms)), "SMS");
                sms.put("expires_at", java.time.Instant.now().minusSeconds(1).toString());
                expect(
                        "ok",
                        outcome(g.gateway.executeCloudCommand(sms)),
                        "an expired repeat reports the real result");
            }
            try (var g = new GatewayFixture(f, context)) {
                expect(
                        "result_unknown",
                        outcome(g.gateway.executeCloudCommand(sms)),
                        "an expired repeat in a new process");
                sms.remove("expires_at");
                expect(
                        "result_unknown",
                        outcome(g.gateway.executeCloudCommand(sms)),
                        "a repeat in a new process");
                check(sent[0] == 1, "sent once");
            }
        } finally {
            SMSCommandExecutor.setRootSender(null);
        }
        try (var phone = new Phone()) {
            var dial = phone.dial();
            expect("ok", outcome(phone.run(dial)), "dial");
            try (var restarted = new GatewayFixture(phone.fixture, phone.context)) {
                expect(
                        "result_unknown",
                        outcome(restarted.gateway.executeCloudCommand(dial)),
                        "dial in a new process");
                check(phone.dials == 1, "dialled once");
            }
        }
    }

    private static void nothingRunsWithoutTheJournal() throws Exception {
        try (var phone = new Phone()) {
            check(phone.context.getFilesDir().delete(), "the disk fails");
            var result = phone.run(phone.dial());
            check(
                    "failed".equals(result.optString("status"))
                            && !"result_unknown".equals(outcome(result))
                            && phone.dials == 0,
                    "no record, no call: " + result);
        }
    }

    private static void slowSMSBlocksNoHangupAndRunsOnce() throws Exception {
        var sending = new CountDownLatch(1);
        var confirmed = new CountDownLatch(1);
        var sent = new java.util.concurrent.atomic.AtomicInteger();
        SMSCommandExecutor.setRootSender((number, body, sim) -> {
            sent.incrementAndGet();
            sending.countDown();
            try {
                confirmed.await();
            } catch (InterruptedException error) {
                throw new AssertionError(error);
            }
            return "ok:1";
        });
        var call = new Call(Call.STATE_ACTIVE, 1, "5550100");
        try (var f = new Fixture(CallRepository.add(call));
                var g = new GatewayFixture(f, smsContext())) {
            var sms = sms();
            java.util.function.Supplier<String> run =
                    () -> {
                        try {
                            return outcome(g.gateway.executeCloudCommand(sms));
                        } catch (Exception error) {
                            throw new AssertionError(error);
                        }
                    };
            var first = CompletableFuture.supplyAsync(run, task -> new Thread(task).start());
            check(sending.await(2, TimeUnit.SECONDS), "sending");
            // The server dropped the socket and repeats the command on the next one.
            var repeat = CompletableFuture.supplyAsync(run, task -> new Thread(task).start());
            var hangup =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return outcome(
                                            g.gateway.executeCloudCommand(
                                                    control("end", incoming())));
                                } catch (Exception error) {
                                    throw new AssertionError(error);
                                }
                            },
                            task -> new Thread(task).start());
            expect("ok", hangup.get(3, TimeUnit.SECONDS), "a slow SMS must not delay a hang-up");
            check(!repeat.isDone(), "the repeat waits for the first run");
            confirmed.countDown();
            expect("ok", first.get(2, TimeUnit.SECONDS), "first run");
            expect("ok", repeat.get(2, TimeUnit.SECONDS), "the repeat gets the same result");
            check(sent.get() == 1, "sent once");
        } finally {
            confirmed.countDown();
            SMSCommandExecutor.setRootSender(null);
            CallRepository.remove(call);
        }
    }

    private static void mediaReaderDoesNotWaitForCommands() throws Exception {
        var call = new Call(Call.STATE_ACTIVE, 1, "5550100");
        try (var f = new Fixture(CallRepository.add(call));
                var g = new GatewayFixture(f)) {
            var queued = new java.util.ArrayDeque<Runnable>();
            set(f.manager, "controls", (java.util.concurrent.Executor) queued::add);
            int[] reads = {0};
            var socket =
                    new StandaloneWebSocket(() -> {
                        if (reads[0]++ > 0) throw new java.io.EOFException("read on");
                        return new StandaloneWebSocket.Message(
                                1,
                                incoming()
                                        .put("action", "end")
                                        .put("command_id", UUID.randomUUID().toString())
                                        .toString()
                                        .getBytes("UTF-8"));
                    });
            Object session = f.active();
            set(session, "webSocket", socket);
            CloudCallManagerTests.readControl(session, socket);
            check(
                    reads[0] == 2 && socket.text.isEmpty(),
                    "the reader goes on before the command ran");
            queued.remove().run();
            check(
                    socket.text.toString().contains("\"ended\"")
                            && socket.closed
                            && !(boolean) field(session, "running"),
                    "the command still ends the session and frees the reader");
        } finally {
            CallRepository.remove(call);
        }
    }
}
