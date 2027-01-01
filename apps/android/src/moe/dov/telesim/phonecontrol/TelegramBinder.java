package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Binds and unbinds the phone. State is process-wide and main-thread only: a pairing code works
 * once, so a recreated Activity must find the running request instead of sending the code again.
 */
final class TelegramBinder {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean running;
    private static Consumer<Result> listener;

    record Result(boolean success, String message) {}

    private TelegramBinder() {}

    static boolean running() {
        return running;
    }

    /** Receives finished requests while its page is open. */
    static void listen(Consumer<Result> next) {
        listener = next;
    }

    /** A page that closes late must not detach the one opened after it. */
    static void unlisten(Consumer<Result> previous) {
        if (listener == previous) listener = null;
    }

    /** Changing credentials during a call would leave the server unable to hang it up. */
    static boolean callActive() {
        return !CallRepository.firstId().isEmpty() || RemoteAudioSessionRegistry.active();
    }

    static void bind(Context context, String server, String code) {
        Context app = context.getApplicationContext();
        run(() -> pair(app, server, code));
    }

    static void unbind(Context context) {
        Context app = context.getApplicationContext();
        run(() -> {
            StandaloneAgentGateway.get(app).unbind();
            return new Result(true, "已解除绑定");
        });
    }

    private interface Task {
        Result call() throws Exception;
    }

    private static void run(Task task) {
        if (running) return;
        running = true;
        WORKER.execute(() -> {
            Result result;
            try {
                result = task.call();
            } catch (Exception error) {
                BridgeLog.error("telegram_binding_failed", error);
                result =
                        new Result(
                                false,
                                error instanceof java.io.IOException
                                        ? TelegramPairing.failure(error)
                                        : "操作没有完成，请重试");
            }
            Result finished = result;
            MAIN.post(() -> {
                running = false;
                if (listener != null) listener.accept(finished);
            });
        });
    }

    private static Result pair(Context app, String server, String code) throws Exception {
        JSONObject request =
                new JSONObject()
                        .put("code", code)
                        .put("agent_id", AndroidAgentIdentity.agentID(app))
                        .put("device_name", AndroidAgentIdentity.deviceName())
                        .put("manufacturer", android.os.Build.MANUFACTURER)
                        .put("model", android.os.Build.MODEL);
        var response =
                new StandaloneRelayClient()
                        .post(
                                new JSONObject().put("relay_url", server),
                                "/v1/pair",
                                request,
                                15_000);
        var outcome = TelegramPairing.answer(server, response.status(), response.body());
        if (outcome.bound())
            StandaloneAgentGateway.get(app).registerPairing(outcome.registration());
        else BridgeLog.info("telegram_pairing_refused status=" + response.status());
        return new Result(outcome.bound(), outcome.message());
    }
}
