package moe.dov.telesim.phonecontrol;

import android.app.role.RoleManager;
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Hands received calls and SMS to the server connection, and runs the commands the server sends.
 */
final class StandaloneAgentGateway {
    private static volatile StandaloneAgentGateway instance;

    static StandaloneAgentGateway get(Context context) {
        StandaloneAgentGateway value = instance;
        if (value == null) {
            synchronized (StandaloneAgentGateway.class) {
                value = instance;
                if (value == null) instance = value = new StandaloneAgentGateway(context);
            }
        }
        return value;
    }

    private final Context context;
    private final StandaloneAgentStore store;
    private final StandaloneSMSStore smsStore;
    private final Object commandsLock = new Object();
    private final Map<String, String> commandResults = new LinkedHashMap<>();
    private final Map<String, AnswerAttempt> answerAttempts =
            java.util.Collections.synchronizedMap(new LinkedHashMap<>());

    /**
     * Android IDs of calls a cloud answer was sent to, whatever its command ID. Guarded by this.
     */
    private final java.util.Set<String> dispatchedAnswers = new java.util.LinkedHashSet<>();

    private final Object smsCommandsLock = new Object();
    private final CommandJournal journal;

    /** Whether the privileged audio bridge accepts connections; replaced in tests. */
    private java.util.function.BooleanSupplier audioBridgeReady =
            () -> probeWithRetries(StandaloneAgentGateway::probeAudioBridge, 3, 300);

    /**
     * The server treats a refusal as final, and the bridge listener restarts with a 250 ms backoff:
     * one failed probe is not a dead bridge. A ready bridge returns on the first probe; a dead one
     * costs two short waits.
     */
    static boolean probeWithRetries(
            java.util.function.BooleanSupplier probe, int attempts, long gapMillis) {
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (probe.getAsBoolean()) return true;
            if (attempt == attempts) break;
            try {
                Thread.sleep(gapMillis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * A cloud answer must not pick up a carrier call that cannot carry voice: the caller would hear
     * silence. Never sends PCM.
     */
    static boolean probeAudioBridge() {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", 7580), 500);
            return true;
        } catch (Exception error) {
            BridgeLog.debug("audio_bridge_probe_failed error=" + error.getClass().getSimpleName());
            return false;
        }
    }

    private static final class AnswerAttempt {
        final String identity;
        Instant expiresAt;
        String result;
        boolean confirmed;

        AnswerAttempt(String identity) {
            this.identity = identity;
        }
    }

    private StandaloneAgentGateway(Context context) {
        this.context = context.getApplicationContext();
        store = new StandaloneAgentStore(context);
        smsStore = new StandaloneSMSStore(context);
        journal =
                new CommandJournal(
                        new java.io.File(this.context.getFilesDir(), "cloud-commands.journal"));
    }

    void registerPairing(JSONObject registration) throws Exception {
        store.saveRegistration(registration);
        StandaloneAgentService.start(context);
        BridgeLog.info("standalone_pairing_saved");
    }

    /**
     * Forgets the server. Without a registration the service drops its command socket; media is
     * closed here.
     */
    void unbind() {
        store.clearRegistration();
        StandaloneCloudMediaManager.get(context).close();
        BridgeLog.info("standalone_unbound");
    }

    void sendCallEvent(JSONObject event) {
        if (store.registration() != null)
            StandaloneAgentService.enqueueCallEvent(context, event.toString());
    }

    void sendSMSEvent(JSONObject event) throws Exception {
        if (smsStore.ingest(event, store.deviceID(), System.currentTimeMillis()))
            StandaloneAgentService.start(context);
    }

    JSONObject executeCloudCommand(JSONObject command) throws Exception {
        return executeCloudCommand(command, () -> true);
    }

    JSONObject executeCloudCommand(
            JSONObject command, java.util.function.BooleanSupplier stillCurrent) throws Exception {
        // One at a time, so a repeat waits for the first result. An SMS can take 45 s and
        // must not keep a call from being hung up meanwhile.
        synchronized ("send_sms".equals(command.optString("type")) ? smsCommandsLock : this) {
            return executeOrderedCloudCommand(command, stillCurrent);
        }
    }

    private JSONObject executeOrderedCloudCommand(
            JSONObject command, java.util.function.BooleanSupplier stillCurrent) throws Exception {
        String commandID = command.optString("command_id", "");
        if (!stillCurrent.getAsBoolean())
            return commandFailure(commandID, "command_configuration_changed");
        String commandKey = commandID.trim().toLowerCase(Locale.ROOT);
        if ("call_control".equals(command.optString("type"))
                && "answer".equals(command.optString("action"))) {
            return executeCloudAnswer(command, commandKey, stillCurrent);
        }
        if (answerAttempts.containsKey(commandKey))
            return commandFailure(commandID, "command_identity_mismatch");
        if (!commandKey.isEmpty()) {
            synchronized (commandsLock) {
                String cached = commandResults.get(commandKey);
                if (cached != null) return new JSONObject(cached);
            }
        }
        if (!commandID.matches("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,36}")) {
            return commandFailure(commandID, "云端命令 ID 无效");
        }
        String type = command.optString("type", "");
        boolean once = "dial".equals(type) || "send_sms".equals(type);
        if (once) {
            try {
                // Accepted by an earlier process, or too long ago to remember the result.
                if (journal.contains(commandKey))
                    return commandFailure(commandID, "result_unknown");
            } catch (java.io.IOException error) {
                return journalFailure(commandID, error);
            }
        }
        String expires = command.optString("expires_at", "");
        if (!expires.isEmpty()) {
            try {
                if (Instant.now().isAfter(Instant.parse(expires))) {
                    return rememberCommand(commandKey, commandFailure(commandID, "云端命令已过期"));
                }
            } catch (Exception invalidExpiry) {
                return rememberCommand(commandKey, commandFailure(commandID, "云端命令有效期无效"));
            }
        }
        String action =
                switch (type) {
                    case "dial" -> "dial";
                    case "send_sms" -> "send_sms";
                    case "dtmf" -> "dtmf";
                    case "call_control" ->
                            "rescue_hangup".equals(command.optString("action"))
                                    ? "end"
                                    : command.optString("action", "");
                    default -> "";
                };
        var media = StandaloneCloudMediaManager.get(context);
        JSONObject call = command.optJSONObject("call");
        boolean hangup = "end".equals(action) || "reject".equals(action);
        String callID = once ? "" : CallRepository.idForAction(action);
        boolean unlessAnswered = false;
        if (CloudCallTarget.requiresIdentity(type)) {
            var location = hangup ? media.locateForHangup(call) : media.locate(call);
            if (location.ended())
                return rememberCommand(commandKey, commandFailure(commandID, "call_ended"));
            // Not remembered: a call that was just dialled may still be linked to this identity.
            if (location.androidID().isBlank()) return commandFailure(commandID, "call_mismatch");
            callID = location.androidID();
            // Nobody answered from the cloud, so whoever is talking picked up the phone itself.
            unlessAnswered = hangup && location.incoming() && !dispatchedAnswers.contains(callID);
        }
        AgentCommand local =
                new AgentCommand(
                        commandID,
                        action,
                        callID,
                        command.optString("number", ""),
                        command.optString("message", ""),
                        command.optString("sim_account", ""));
        var outgoing =
                "dial".equals(action)
                        ? CallRepository.observeOutgoing(command.optString("number", ""))
                        : null;
        StandaloneCloudMediaManager.Descriptor dialled = null;
        boolean keepIdentity = false;
        try {
            if (!stillCurrent.getAsBoolean())
                return commandFailure(commandID, "command_configuration_changed");
            if (outgoing != null) {
                try {
                    dialled = media.registerOutgoing(call, outgoing);
                } catch (IllegalArgumentException invalid) {
                    return rememberCommand(commandKey, commandFailure(commandID, "云端通话信息无效，没有拨号"));
                }
            }
            if (once) {
                try {
                    if (!journal.accept(commandKey))
                        return commandFailure(commandID, "result_unknown");
                } catch (java.io.IOException error) {
                    return journalFailure(commandID, error);
                }
            }
            AgentCommandDispatcher.Result result = execute(local, unlessAnswered);
            if (outgoing != null
                    && !result.success()
                    && TelecomInvocation.mayStillRun(result.error())) {
                keepIdentity = true; // The hang-up that follows must find the call if it appears.
                return rememberCommand(commandKey, commandFailure(commandID, "result_unknown"));
            }
            if (hangup && !result.success() && CloudCallTarget.requiresIdentity(type)) {
                var location = media.locate(call);
                if (location.ended())
                    return rememberCommand(commandKey, commandFailure(commandID, "call_ended"));
                if (unlessAnswered && location.connected())
                    return commandFailure(commandID, "answered_on_phone");
            }
            JSONObject output =
                    new JSONObject()
                            .put("command_id", commandID)
                            .put("status", result.success() ? "completed" : "failed");
            if (result.success()) {
                JSONObject detail = new JSONObject();
                if ("send_sms".equals(action))
                    detail.put("sent", true).put("segments", result.segments());
                else if ("dial".equals(action)) {
                    detail.put("dialing", true).put("android_confirmed", true);
                    // This uncached path runs once per command. Replayed completions must not
                    // restart media, replace its ownership observation, or resurrect ended calls.
                    keepIdentity = true;
                    media.startOutgoing(dialled);
                } else if ("answer".equals(action))
                    detail.put("answered", true).put("android_confirmed", true);
                else if ("end".equals(action) || "reject".equals(action))
                    detail.put("ended", true).put("android_confirmed", true);
                else detail.put("sent", true);
                output.put("result", detail);
            } else {
                output.put("error", result.error());
            }
            return rememberCommand(commandKey, output);
        } finally {
            if (!keepIdentity && outgoing != null) {
                if (dialled != null) media.forgetOutgoing(dialled);
                outgoing.close();
            }
        }
    }

    private static JSONObject journalFailure(String id, java.io.IOException error)
            throws Exception {
        BridgeLog.info(
                "standalone_command_journal_failed error=" + error.getClass().getSimpleName());
        return commandFailure(id, "手机存储出错，这次没有执行");
    }

    /** Legacy wire `answer` means media preparation for an owned outgoing call. */
    private JSONObject executeCloudAnswer(
            JSONObject command, String key, java.util.function.BooleanSupplier stillCurrent)
            throws Exception {
        String id = command.optString("command_id", "");
        if (!id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27,36}"))
            return commandFailure(id, "invalid_command_id");
        synchronized (commandsLock) {
            if (commandResults.containsKey(key))
                return commandFailure(id, "command_identity_mismatch");
        }
        JSONObject call = command.optJSONObject("call");
        if (call == null) return commandFailure(id, "call_mismatch");
        String identity =
                new JSONArray()
                        .put(call.optString("call_id"))
                        .put(call.optString("call_uuid").toLowerCase(Locale.ROOT))
                        .put(call.optLong("generation", -1))
                        .toString();
        AnswerAttempt attempt = answerAttempts.get(key);
        if (attempt != null && !attempt.identity.equals(identity))
            return commandFailure(id, "command_identity_mismatch");
        if (attempt == null) {
            attempt = new AnswerAttempt(identity);
            answerAttempts.put(key, attempt);
            while (answerAttempts.size() > 128)
                answerAttempts.remove(answerAttempts.keySet().iterator().next());
        }
        // HTTP and media retries share an intent. Omitting/changing expires_at on
        // the media frame cannot extend an expiry already supplied by Relay.
        String expires = command.optString("expires_at", "");
        if (!expires.isEmpty()) {
            try {
                Instant supplied = Instant.parse(expires);
                if (attempt.expiresAt == null || supplied.isBefore(attempt.expiresAt))
                    attempt.expiresAt = supplied;
            } catch (Exception invalid) {
                return commandFailure(id, "invalid_command_expiry");
            }
        }
        // Expiry limits first execution, not restoration of an already confirmed
        // media session (the server reuses the answer ID for the lifetime of a call).
        // Such replays still resolve the exact live call below and invoke no answer.
        if (!attempt.confirmed
                && attempt.expiresAt != null
                && !Instant.now().isBefore(attempt.expiresAt))
            return commandFailure(id, "command_expired");
        if (!stillCurrent.getAsBoolean())
            return commandFailure(id, "command_configuration_changed");
        var target = StandaloneCloudMediaManager.get(context).cloudAnswerTarget(call);
        if (target == null) return commandFailure(id, "call_mismatch");
        if (target.waitingForTelecom()) return commandFailure(id, "call_not_ready");
        int state = target.state();
        if (state < 0
                || state == android.telecom.Call.STATE_DISCONNECTING
                || state == android.telecom.Call.STATE_DISCONNECTED)
            return commandFailure(id, "call_ended");
        if (target.outgoing()) {
            if (state != android.telecom.Call.STATE_DIALING
                    && state != android.telecom.Call.STATE_CONNECTING
                    && state != android.telecom.Call.STATE_SELECT_PHONE_ACCOUNT
                    && state != android.telecom.Call.STATE_ACTIVE
                    && state != android.telecom.Call.STATE_HOLDING)
                return commandFailure(id, "call_not_ready");
            // ACK only grants the existing state-gated PCM loop permission to
            // prepare. It neither invokes Telecom.answer nor declares ACTIVE.
            attempt.confirmed = true;
            return new JSONObject()
                    .put("command_id", id)
                    .put("status", "completed")
                    .put(
                            "result",
                            new JSONObject()
                                    .put("media_prepared", true)
                                    .put("android_confirmed", true));
        }
        // A timed-out incoming answer can later be confirmed without invoking it
        // again. Never blindly retry a Telecom side effect with an unknown result.
        if (state == android.telecom.Call.STATE_ACTIVE
                || state == android.telecom.Call.STATE_HOLDING) {
            if (!dispatchedAnswers.contains(target.androidID()))
                return commandFailure(id, "answered_on_phone");
            attempt.confirmed = true;
            attempt.result =
                    new JSONObject()
                            .put("command_id", id)
                            .put("status", "completed")
                            .put(
                                    "result",
                                    new JSONObject()
                                            .put("answered", true)
                                            .put("android_confirmed", true))
                            .toString();
            return new JSONObject(attempt.result);
        }
        if (attempt.confirmed) return commandFailure(id, "call_not_ready");
        if (attempt.result != null) return new JSONObject(attempt.result);
        if (state != android.telecom.Call.STATE_RINGING)
            return commandFailure(id, "call_not_ready");
        // Refuse before reserving the attempt: the same queued answer may succeed once
        // the bridge is back, and the call keeps ringing instead of connecting silently.
        if (!audioBridgeReady.getAsBoolean()) return commandFailure(id, "audio_bridge_unavailable");
        // Probing can wait through a bridge restart. Revalidate the authorization and
        // exact Telecom call after that wait, before any answer side effect.
        if (attempt.expiresAt != null && !Instant.now().isBefore(attempt.expiresAt))
            return commandFailure(id, "command_expired");
        if (!stillCurrent.getAsBoolean())
            return commandFailure(id, "command_configuration_changed");
        var refreshed = StandaloneCloudMediaManager.get(context).cloudAnswerTarget(call);
        if (refreshed == null || !target.androidID().equals(refreshed.androidID()))
            return commandFailure(id, "call_mismatch");
        state = refreshed.state();
        if (state < 0
                || state == android.telecom.Call.STATE_DISCONNECTING
                || state == android.telecom.Call.STATE_DISCONNECTED)
            return commandFailure(id, "call_ended");
        if (state == android.telecom.Call.STATE_ACTIVE
                || state == android.telecom.Call.STATE_HOLDING) {
            if (!dispatchedAnswers.contains(target.androidID()))
                return commandFailure(id, "answered_on_phone");
            attempt.confirmed = true;
            attempt.result =
                    new JSONObject()
                            .put("command_id", id)
                            .put("status", "completed")
                            .put(
                                    "result",
                                    new JSONObject()
                                            .put("answered", true)
                                            .put("android_confirmed", true))
                            .toString();
            return new JSONObject(attempt.result);
        }
        if (refreshed.waitingForTelecom() || state != android.telecom.Call.STATE_RINGING)
            return commandFailure(id, "call_not_ready");
        // Reserve before dispatch; an exception is also an unknown outcome.
        attempt.result = commandFailure(id, "answer_result_unknown").toString();
        dispatchedAnswers.add(target.androidID());
        while (dispatchedAnswers.size() > 128)
            dispatchedAnswers.remove(dispatchedAnswers.iterator().next());
        AgentCommandDispatcher.Result result =
                execute(new AgentCommand(id, "answer", target.androidID(), "", "", ""));
        JSONObject output =
                result.success()
                        ? new JSONObject()
                                .put("command_id", id)
                                .put("status", "completed")
                                .put(
                                        "result",
                                        new JSONObject()
                                                .put("answered", true)
                                                .put("android_confirmed", true))
                        : commandFailure(id, result.error());
        attempt.result = output.toString();
        attempt.confirmed = result.success();
        return output;
    }

    private static JSONObject commandFailure(String id, String error) throws Exception {
        return new JSONObject().put("command_id", id).put("status", "failed").put("error", error);
    }

    private JSONObject rememberCommand(String commandKey, JSONObject output) {
        if (commandKey.isEmpty()) return output;
        synchronized (commandsLock) {
            commandResults.put(commandKey, output.toString());
            while (commandResults.size() > 128) {
                commandResults.remove(commandResults.keySet().iterator().next());
            }
        }
        return output;
    }

    private AgentCommandDispatcher.Result execute(AgentCommand command) {
        return execute(command, false);
    }

    private AgentCommandDispatcher.Result execute(AgentCommand command, boolean unlessAnswered) {
        RoleManager roles = context.getSystemService(RoleManager.class);
        boolean dialer = roles != null && roles.isRoleHeld(RoleManager.ROLE_DIALER);
        return AgentCommandDispatcher.execute(
                command,
                dialer,
                value -> {
                    CallRepository.ActionResult result =
                            CallRepository.execute(context, value, unlessAnswered);
                    return new AgentCommandDispatcher.Result(result.success, result.error, 0);
                },
                value -> SMSCommandExecutor.execute(context, value));
    }
}
