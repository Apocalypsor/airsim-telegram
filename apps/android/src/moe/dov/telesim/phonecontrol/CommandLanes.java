package moe.dov.telesim.phonecontrol;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs commands away from the thread that reads their socket, so pings are answered meanwhile. Call
 * commands keep their order; a slow SMS has its own lane and cannot delay a hang-up.
 */
final class CommandLanes {
    private final ExecutorService calls = Executors.newSingleThreadExecutor();
    private final ExecutorService messages = Executors.newSingleThreadExecutor();

    void run(boolean message, StandaloneWebSocket socket, Callable<String> command) {
        (message ? messages : calls)
                .execute(() -> {
                    try {
                        socket.writeText(command.call());
                    } catch (Exception error) {
                        // The gateway keeps the result for the repeat after reconnecting.
                        BridgeLog.error("standalone_command_reply_failed", error);
                        socket.close();
                    }
                });
    }

    /** Lets a running command finish: interrupting an SMS would lose its outcome. */
    void stop() {
        calls.shutdown();
        messages.shutdown();
    }
}
