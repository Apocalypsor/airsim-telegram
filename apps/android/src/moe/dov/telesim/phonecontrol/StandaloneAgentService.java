package moe.dov.telesim.phonecontrol;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that keeps the phone connected to the server: registration, heartbeat, events
 * and commands.
 */
public final class StandaloneAgentService extends Service {
    private static final Queue<String> CALL_EVENTS = new ConcurrentLinkedQueue<>();
    private static final ServiceStartGate START_GATE = new ServiceStartGate();

    /** Android announces a swapped SIM some seconds before it can be used for calls. */
    private static final long SIM_SETTLE_MILLIS = 30_000;

    private static volatile StandaloneAgentService instance;
    private static final java.util.concurrent.atomic.AtomicBoolean manualHeartbeatRunning =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService worker = Executors.newFixedThreadPool(3);
    private final RelayCommandRetryState smsTransport = new RelayCommandRetryState();
    private volatile CloudSMSStatus smsStatus;

    private record SMSSnapshot(
            RelayCommandConfiguration.Snapshot<JSONObject> configuration,
            long epoch,
            CloudSMSStatus status) {}

    // A ringing call must not wait behind heartbeat, registration or command I/O.
    private final ExecutorService eventWorker = Executors.newSingleThreadExecutor();
    private final Object callEventLock = new Object();
    private final CommandLanes commandLanes = new CommandLanes();
    private final NotificationUpdateGate notificationGate = new NotificationUpdateGate();
    private volatile boolean running;
    private StandaloneAgentStore store;
    private StandaloneRelayClient relay;
    private int syncedRegistrationHash;
    private final RelayRegistrationRecovery registrationRecovery = new RelayRegistrationRecovery();
    private final CloudCallRetryPolicy callEventRetry = new CloudCallRetryPolicy();
    private final RelayHeartbeatSchedule heartbeatSchedule = new RelayHeartbeatSchedule();

    /** Its own thread, so a slow SMS scan or command cannot delay a heartbeat. */
    private final java.util.concurrent.ScheduledExecutorService heartbeatWorker =
            Executors.newSingleThreadScheduledExecutor();

    private RelayStandbyMonitor standby;
    private volatile long registeredEpoch = -1;
    private volatile long simsChangedAt = -SIM_SETTLE_MILLIS;
    private volatile String reportedSIMs = "";
    private final CloudSMSUploader smsUploader = new CloudSMSUploader();
    private long lastCommandPoll;
    private volatile StandaloneWebSocket commandSocket;
    private volatile boolean commandChannelConnected;
    private volatile long commandEpoch = -1, commandTransport = -1, commandHeardAt;

    /** Ends the pause of the command loop early. */
    private final java.util.concurrent.Semaphore commandWake =
            new java.util.concurrent.Semaphore(0);

    private final RelayCommandRetryState commandRetry = new RelayCommandRetryState();
    private RelayCommandConfiguration<JSONObject> commandConfiguration;

    /** Why the command channel of this configuration epoch is down; null once it connects. */
    private record LinkFailure(long epoch, String reason) {}

    private volatile LinkFailure linkFailure;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener
            commandPreferences = (preferences, key) -> smsSnapshot();

    /** False when Android refused, as it may while the app is in the background. */
    public static boolean start(Context context) {
        try {
            return START_GATE.request(() ->
                    context.startForegroundService(
                                    new Intent(context, StandaloneAgentService.class))
                            != null)
                    != ServiceStartGate.Result.REJECTED;
        } catch (RuntimeException error) {
            BridgeLog.error("standalone_agent_start_failed", error);
            return false;
        }
    }

    /** Explicit user action; call off the UI thread. */
    static void sendManualHeartbeat() throws Exception {
        if (!manualHeartbeatRunning.compareAndSet(false, true))
            throw new IllegalStateException("心跳正在发送，请稍候");
        try {
            performManualHeartbeat();
        } finally {
            manualHeartbeatRunning.set(false);
        }
    }

    private static void performManualHeartbeat() throws Exception {
        StandaloneAgentService active = instance;
        if (active == null || !active.running)
            throw new IllegalStateException("后台服务没有运行，请重新打开 App");
        var snapshot = active.commandConfiguration.snapshot();
        if (snapshot.scope() == null) throw new IllegalStateException("还没有绑定 Telegram 机器人，或绑定已解除");
        active.relay.postJSON(
                snapshot.registration(),
                "/v1/devices/register",
                RelayRegistrationPayload.forRelay(snapshot.registration()),
                15_000);
        if (!active.commandConfiguration.isCurrent(snapshot))
            throw new IllegalStateException("连接配置已变更，请重新发送");
        active.sendHeartbeat(snapshot);
        BridgeLog.info("standalone_manual_heartbeat_accepted");
    }

    /** Call after a SIM was swapped or renamed. */
    static void reportSIMs() {
        StandaloneAgentService active = instance;
        if (active != null) active.simsChangedAt = android.os.SystemClock.elapsedRealtime();
    }

    /** Waiting for the next heartbeat would show an SMS under the number of the old card. */
    private boolean unreportedSIMs() {
        return android.os.SystemClock.elapsedRealtime() - simsChangedAt < SIM_SETTLE_MILLIS
                && !SimSlotJson.identity(SimSlotJson.slots(this)).equals(reportedSIMs);
    }

    static void enqueueCallEvent(Context context, String json) {
        CALL_EVENTS.add(json);
        start(context);
        StandaloneAgentService active = instance;
        if (active != null) active.eventWorker.execute(active::flushCallEvents);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // Android starts the FGS promotion deadline when startForegroundService() returns.
        // Promote before any preference, disk, or Shizuku initialization can delay onCreate().
        startForeground(
                BridgeNotification.WATCHDOG_ID,
                BridgeNotification.startup(this, "正在启动"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        BridgeNotification.clearAgentStopped(this);
        store = new StandaloneAgentStore(this);
        relay = new StandaloneRelayClient();
        commandConfiguration =
                new RelayCommandConfiguration<>(
                        store::registration, this::commandScope, commandRetry);
        standby = new RelayStandbyMonitor(this, this::signal);
        running = true;
        instance = this;
        START_GATE.created(this);
        getSharedPreferences("standalone_agent", MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(commandPreferences);
        ShizukuBridgeManager.get(this).ensureStarted();
        SimSlotJson.startSignals(this);
        SIMSlotObserver.start(
                this,
                () -> {
                    SimSlotJson.startSignals(this);
                    reportSIMs();
                });
        standby.start();
        heartbeatWorker.scheduleWithFixedDelay(
                () -> heartbeatCycle(RelayStandbyMonitor.Event.TICK),
                0,
                2,
                java.util.concurrent.TimeUnit.SECONDS);
        worker.execute(this::loop);
        worker.execute(this::commandLoop);
        worker.execute(this::smsLoop);
        BridgeLog.info("standalone_agent_created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Wakes a sleeping phone for its heartbeat, and brings back a killed agent on the way. */
    public static final class HeartbeatAlarm extends android.content.BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            StandaloneAgentService active = instance;
            if (active == null) start(context);
            else active.signal(RelayStandbyMonitor.Event.ALARM);
        }
    }

    private void signal(RelayStandbyMonitor.Event event) {
        // The CPU may stop again before the other thread gets to run.
        RelayPower power = RelayPower.hold(this, 30_000);
        try {
            heartbeatWorker.execute(() -> {
                try (power) {
                    heartbeatCycle(event);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopped) {
            power.close();
        }
    }

    private void heartbeatCycle(RelayStandbyMonitor.Event event) {
        if (!running) return;
        try {
            var snapshot = commandConfiguration.snapshot();
            long epoch = snapshot.epoch();
            if (snapshot.scope() == null || registeredEpoch != epoch) return;
            heartbeatSchedule.screenOff(standby.screenOff());
            long now = android.os.SystemClock.elapsedRealtime();
            if (recoverCommandChannel(event, epoch, now)
                    || event == RelayStandbyMonitor.Event.RESTORED
                    || unreportedSIMs()) heartbeatSchedule.recover(epoch, now);
            if (heartbeatSchedule.due(epoch, now)) {
                try (RelayPower power = RelayPower.hold(this, 30_000)) {
                    sendHeartbeat(snapshot);
                    registrationRecovery.onAuthenticated();
                    commandRetry.serverAnswered(epoch, android.os.SystemClock.elapsedRealtime());
                    if (!commandConnected(epoch)) commandWake.release();
                } catch (Exception error) {
                    registrationRecovery.onFailure(error, android.os.SystemClock.elapsedRealtime());
                    BridgeLog.error("standalone_heartbeat_failed", error);
                }
            }
            standby.schedule(heartbeatSchedule.deadline(epoch));
        } catch (RuntimeException error) {
            // Escaping would end the timer, and with it every later heartbeat.
            BridgeLog.error("standalone_heartbeat_cycle_failed", error);
        }
    }

    /** True when the command channel was given up for a new one. */
    private boolean recoverCommandChannel(RelayStandbyMonitor.Event event, long epoch, long now) {
        boolean resumed =
                event == RelayStandbyMonitor.Event.RESUME
                        || event == RelayStandbyMonitor.Event.RESTORED;
        var link = commandLink(epoch, now);
        // A pause counted by a sleeping CPU may be over by now.
        if (link == RelayCommandRetryState.Link.DETACHED) commandWake.release();
        if (!commandRetry.shouldRecover(
                epoch, now, link, resumed, event == RelayStandbyMonitor.Event.HANDOVER))
            return false;
        commandRetry.abandonTransport(epoch, now);
        commandWake.release();
        BridgeLog.info("standalone_command_reconnect cause=" + event + " link=" + link);
        return true;
    }

    private RelayCommandRetryState.Link commandLink(long epoch, long now) {
        return RelayCommandRetryState.health(
                commandChannelConnected
                        && commandEpoch == epoch
                        && commandRetry.isCurrent(epoch, commandTransport),
                now,
                commandHeardAt);
    }

    private boolean commandConnected(long epoch) {
        return commandLink(epoch, android.os.SystemClock.elapsedRealtime())
                == RelayCommandRetryState.Link.FRESH;
    }

    private void loop() {
        int failures = 0;
        while (running) {
            try {
                SMSInboxScanner.scanIfDue(this);
                var snapshot = commandConfiguration.snapshot();
                JSONObject registration = snapshot.registration();
                if (registration == null) {
                    update("等待绑定 Telegram");
                    Thread.sleep(2_000);
                    continue;
                }
                if (!syncRegistration(snapshot)) {
                    CALL_EVENTS.clear();
                    update(TelegramLinkStatus.REVOKED);
                    Thread.sleep(2_000);
                    continue;
                }
                registeredEpoch = snapshot.epoch();
                long now = System.currentTimeMillis();
                flushCallEvents();
                if (commandConfiguration.isCurrent(snapshot)
                        && CommandPollingPolicy.shouldPoll(
                                commandConnected(snapshot.epoch()),
                                lastCommandPoll,
                                now,
                                commandRetry.remainingMillis(
                                        android.os.SystemClock.elapsedRealtime()))) {
                    lastCommandPoll = now;
                    long transport = commandRetry.transport();
                    try {
                        pollCommands(snapshot);
                    } catch (Exception error) {
                        if (commandConfiguration.isCurrent(snapshot))
                            commandFailure(snapshot.epoch(), transport, -1, error);
                    }
                }
                failures = 0;
                update(linkStatus(this).title());
                Thread.sleep(2_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                failures++;
                registrationRecovery.onFailure(error, android.os.SystemClock.elapsedRealtime());
                BridgeLog.error("standalone_agent_cycle_failed failures=" + failures, error);
                update("正在重连 · " + failures);
                try {
                    Thread.sleep(RelayRetryPolicy.delayMillis(failures, error));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** False while the server refuses this binding. */
    private boolean syncRegistration(RelayCommandConfiguration.Snapshot<JSONObject> snapshot)
            throws Exception {
        JSONObject registration = snapshot.registration();
        JSONObject payload = RelayRegistrationPayload.forRelay(registration);
        String key = RelayRegistrationPayload.syncKey(registration);
        int hash = key.hashCode();
        // A Relay 401 means the device record is gone; re-post the unchanged registration. The
        // signal is one-shot, so a failed re-post waits for the next back-off window instead of
        // retrying every cycle.
        if (registrationRecovery.takeResync(android.os.SystemClock.elapsedRealtime())) {
            BridgeLog.info("standalone_relay_reregister reason=unauthorized");
        } else if (registrationRecovery.revoked(key)) {
            return false;
        } else if (hash == syncedRegistrationHash) {
            return true;
        }
        try {
            relay.postJSON(registration, "/v1/devices/register", payload, 15_000);
        } catch (RelayHTTPException error) {
            if (error.statusCode() != 401) throw error;
            registrationRecovery.onRegistrationRefused(key);
            BridgeLog.info("standalone_registration_refused");
            return false;
        }
        registrationRecovery.onRegistered();
        if (hash != syncedRegistrationHash) {
            // A new binding needs the model, battery and SIM list now, not two minutes later.
            heartbeatSchedule.recover(snapshot.epoch(), android.os.SystemClock.elapsedRealtime());
        }
        syncedRegistrationHash = hash;
        BridgeLog.info("standalone_relay_registration_synced");
        return true;
    }

    /** Cheap enough for the status page to poll. */
    static TelegramLinkStatus linkStatus(Context context) {
        StandaloneAgentService active = instance;
        if (active == null) {
            // Android creates the service shortly after the process; only a longer absence is a
            // fault.
            boolean starting =
                    android.os.SystemClock.elapsedRealtime()
                                    - android.os.Process.getStartElapsedRealtime()
                            < 10_000;
            return TelegramLinkStatus.of(
                    new StandaloneAgentStore(context).registration(),
                    false,
                    false,
                    starting ? "" : "后台服务没有运行，请重新打开 App");
        }
        var snapshot = active.commandConfiguration.snapshot();
        JSONObject registration = snapshot.registration();
        LinkFailure failure = active.linkFailure;
        return TelegramLinkStatus.of(
                registration,
                registration != null
                        && active.registrationRecovery.revoked(
                                RelayRegistrationPayload.syncKey(registration)),
                active.commandConnected(snapshot.epoch()),
                failure == null || failure.epoch() != snapshot.epoch() ? "" : failure.reason());
    }

    private void sendHeartbeat(RelayCommandConfiguration.Snapshot<JSONObject> snapshot)
            throws Exception {
        JSONObject registration = snapshot.registration();
        JSONArray sims = SimSlotJson.slots(this);
        JSONObject heartbeat =
                RelayRegistrationPayload.forRelay(registration)
                        .put("device_name", AndroidAgentIdentity.deviceName())
                        .put("model", android.os.Build.MODEL)
                        .put("battery", AndroidBatteryStatus.snapshot(this))
                        .put("sim_slots", sims);
        try {
            relay.postJSON(registration, "/v1/events/heartbeat", heartbeat, 12_000);
        } catch (Exception error) {
            heartbeatSchedule.failed(
                    snapshot.epoch(), android.os.SystemClock.elapsedRealtime(), error);
            throw error;
        }
        heartbeatSchedule.succeeded(snapshot.epoch(), android.os.SystemClock.elapsedRealtime());
        reportedSIMs = SimSlotJson.identity(sims);
        store.recordHeartbeat();
    }

    private void pollCommands(RelayCommandConfiguration.Snapshot<JSONObject> snapshot)
            throws Exception {
        JSONObject registration = snapshot.registration();
        JSONObject batch =
                relay.postJSON(
                        registration,
                        "/v2/commands/pull",
                        RelayRegistrationPayload.forRelay(registration),
                        12_000);
        JSONArray commands = batch.optJSONArray("commands");
        if (commands == null) return;
        for (int index = 0; index < commands.length(); index++) {
            if (!commandConfiguration.isCurrent(snapshot)) return;
            JSONObject command = commands.getJSONObject(index);
            if (!agentID(registration).equals(command.optString("target_agent_id"))) continue;
            String commandID = command.optString("command_id", "").toLowerCase();
            if (commandID.isBlank()) continue;
            JSONObject result;
            try {
                // The gateway also judges expiry: a repeat must report what the first run did.
                result =
                        StandaloneAgentGateway.get(this)
                                .executeCloudCommand(
                                        command, () -> commandConfiguration.isCurrent(snapshot));
            } catch (Exception error) {
                result =
                        new JSONObject()
                                .put("command_id", commandID)
                                .put("status", "failed")
                                .put("error", DebugRedactor.sanitize(error.getMessage()));
            }
            JSONObject completion = RelayRegistrationPayload.forRelay(registration);
            for (String key : new String[] {"command_id", "status", "result", "error"}) {
                if (result.has(key)) completion.put(key, result.get(key));
            }
            if (!commandConfiguration.isCurrent(snapshot)) return;
            relay.postJSON(registration, "/v2/commands/complete", completion, 12_000);
        }
    }

    private void commandLoop() {
        RelayPower outage = null;
        while (running) {
            StandaloneWebSocket socket = null;
            long connectedAt = -1;
            long epoch = -1;
            final long transport = commandRetry.transport();
            RelayCommandConfiguration.Snapshot<JSONObject> snapshot = null;
            try {
                snapshot = commandConfiguration.snapshot();
                JSONObject registration = snapshot.registration();
                epoch = snapshot.epoch();
                if (!commandRetry.isCurrent(epoch)) {
                    Thread.sleep(2_000);
                    continue;
                }
                long cooldown =
                        commandRetry.remainingMillis(android.os.SystemClock.elapsedRealtime());
                if (cooldown > 0) {
                    // Most interruptions are over within a minute, such as a server update. After
                    // that the phone may sleep between attempts; the heartbeat alarm wakes it.
                    if (outage == null) outage = RelayPower.hold(this, 60_000);
                    if (commandWake.tryAcquire(
                            Math.min(2_000, cooldown), java.util.concurrent.TimeUnit.MILLISECONDS))
                        commandWake.drainPermits();
                    continue;
                }
                URI relayURI = URI.create(registration.getString("relay_url"));
                String deviceID =
                        URLEncoder.encode(registration.getString("device_id"), "UTF-8")
                                .replace("+", "%20");
                URI endpoint =
                        URI.create(
                                "wss://"
                                        + relayURI.getRawAuthority()
                                        + "/v2/devices/"
                                        + deviceID
                                        + "/commands/connect?agent_id="
                                        + URLEncoder.encode(agentID(registration), "UTF-8")
                                                .replace("+", "%20"));
                final long connectionEpoch = epoch;
                try (RelayPower power = RelayPower.hold(this, 30_000)) {
                    socket =
                            StandaloneWebSocket.connect(
                                    endpoint,
                                    registration.getString("device_secret"),
                                    attempt ->
                                            commandRetry.attach(
                                                    connectionEpoch, transport, attempt),
                                    () ->
                                            (javax.net.ssl.SSLSocket)
                                                    javax.net.ssl.SSLSocketFactory.getDefault()
                                                            .createSocket());
                }
                if (!running || !commandRetry.attach(epoch, transport, socket)) continue;
                commandSocket = socket;
                connectedAt = android.os.SystemClock.elapsedRealtime();
                commandEpoch = epoch;
                commandTransport = transport;
                commandHeardAt = connectedAt;
                commandChannelConnected = true;
                linkFailure = null;
                if (outage != null) outage.close();
                outage = null;
                socket.onInbound(() -> {
                    commandHeardAt = android.os.SystemClock.elapsedRealtime();
                    // The ping that woke the phone is the cheapest moment for a due heartbeat.
                    if (heartbeatSchedule.due(connectionEpoch, commandHeardAt))
                        signal(RelayStandbyMonitor.Event.TRAFFIC);
                });
                socket.setReadTimeout(20_000);
                BridgeLog.info("standalone_command_channel_connected");
                final var commandSnapshot = snapshot;
                final var owner = socket;
                while (running
                        && commandConfiguration.isCurrent(snapshot)
                        && commandRetry.isCurrent(epoch, transport)) {
                    try {
                        StandaloneWebSocket.Message message = socket.read();
                        if (message.opcode() != 1) continue;
                        JSONObject command =
                                new JSONObject(
                                        new String(message.payload(), StandardCharsets.UTF_8));
                        if (!commandConfiguration.isCurrent(snapshot)) break;
                        if (!agentID(registration).equals(command.optString("target_agent_id")))
                            continue;
                        commandLanes.run(
                                "send_sms".equals(command.optString("type")),
                                owner,
                                () ->
                                        StandaloneAgentGateway.get(this)
                                                .executeCloudCommand(
                                                        command,
                                                        () ->
                                                                commandConfiguration.isCurrent(
                                                                        commandSnapshot))
                                                .toString());
                    } catch (SocketTimeoutException timeout) {
                        if (!commandConnected(epoch)) throw timeout;
                        socket.writePing("command-keepalive".getBytes(StandardCharsets.US_ASCII));
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                if (running && commandConfiguration.isCurrent(snapshot))
                    commandFailure(epoch, transport, connectedAt, error);
            } finally {
                commandChannelConnected = false;
                commandSocket = null;
                if (socket != null) socket.close();
            }
        }
    }

    /** What one connection is valid for, or null while there must be none. */
    private String commandScope(JSONObject registration) {
        if (!running
                || registration == null
                || !RelayCommandRetryState.validAgentID(agentID(registration))
                || registrationRecovery.revoked(RelayRegistrationPayload.syncKey(registration)))
            return null;
        return new JSONArray()
                .put(registration.optString("relay_url"))
                .put(registration.optString("device_id"))
                .put(registration.optString("device_secret"))
                .put(agentID(registration))
                .toString();
    }

    private static String agentID(JSONObject registration) {
        return registration.optString("android_agent_id", "");
    }

    private void commandFailure(long epoch, long transport, long connectedAt, Throwable error) {
        long now = android.os.SystemClock.elapsedRealtime();
        registrationRecovery.onFailure(error, now);
        RetryDecision decision =
                commandRetry.failedFor(
                        epoch,
                        transport,
                        now,
                        connectedAt < 0 ? 0 : Math.max(0, now - connectedAt),
                        error,
                        java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        if (decision == null) return;
        linkFailure = new LinkFailure(epoch, TelegramPairing.failure(error));
        BridgeLog.info(
                "standalone_command_retry reason="
                        + decision.reason()
                        + " tier="
                        + decision.failures()
                        + " delay_ms="
                        + decision.delayMillis()
                        + " fallback=false");
    }

    private void flushCallEvents() {
        JSONObject registration = store.registration();
        if (commandScope(registration) == null) return;
        synchronized (callEventLock) {
            for (int attempt = 0; attempt < 3; attempt++) {
                String encoded = CALL_EVENTS.peek();
                if (encoded == null) return;
                try {
                    StandaloneCloudMediaManager.get(this)
                            .handleCallEvent(registration, new JSONObject(encoded), relay);
                    CALL_EVENTS.poll();
                } catch (Exception error) {
                    if (callEventRetry.shouldDrop(
                            encoded, error, android.os.SystemClock.elapsedRealtime())) {
                        // A refused or long-failing event must not hold every later event,
                        // including the "ended" that closes the cloud call, behind it.
                        CALL_EVENTS.poll();
                        BridgeLog.info(
                                "standalone_call_event_dropped "
                                        + CloudCallRetryPolicy.describe(error));
                        try {
                            StandaloneCloudMediaManager.get(this).abandonCallEvent(encoded);
                        } catch (RuntimeException abandonError) {
                            // The event is already out of the queue; escaping here would end the
                            // single event-worker thread and crash the process.
                            BridgeLog.error("standalone_call_event_drop_failed", abandonError);
                        }
                        continue;
                    }
                    BridgeLog.info(
                            "standalone_call_event_retry failures="
                                    + (attempt + 1)
                                    + " "
                                    + CloudCallRetryPolicy.describe(error));
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (attempt == 2) return;
                }
            }
        }
    }

    static CloudSMSStatus.Summary smsSummary() {
        var active = instance;
        var status = active == null || !active.running ? null : active.smsStatus;
        return status == null ? CloudSMSStatus.Summary.EMPTY : status.summary();
    }

    private synchronized SMSSnapshot smsSnapshot() {
        var snapshot = commandConfiguration.snapshot();
        long epoch =
                smsTransport.configure(
                        snapshot.scope() == null ? null : Long.toString(snapshot.epoch()));
        smsStatus =
                snapshot.scope() == null ? null : CloudSMSStatus.forConnection(smsStatus, epoch);
        return new SMSSnapshot(snapshot, epoch, smsStatus);
    }

    private void smsLoop() {
        while (running) {
            try {
                var snapshot = smsSnapshot();
                if (snapshot.configuration().scope() != null) uploadSMS(snapshot);
            } catch (Exception error) {
                BridgeLog.info(
                        "standalone_sms_cycle_failed type=" + error.getClass().getSimpleName());
            }
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void uploadSMS(SMSSnapshot snapshot) throws Exception {
        JSONObject registration = snapshot.configuration().registration();
        StandaloneSMSStore smsStore = new StandaloneSMSStore(this);
        Map<String, JSONObject> messages = new LinkedHashMap<>();
        for (JSONObject message : smsStore.pending(registration.getString("device_id"))) {
            messages.put(message.getString("delivery_id"), message);
        }
        java.util.function.BooleanSupplier current =
                () ->
                        running
                                && commandConfiguration.isCurrent(snapshot.configuration())
                                && smsTransport.isCurrent(snapshot.epoch());
        // One SMS the server refuses must neither stall the others nor fail the agent cycle.
        CloudSMSStatus status = snapshot.status();
        smsUploader.flush(
                new ArrayList<>(messages.keySet()),
                status.observe(
                        messages.keySet(),
                        id ->
                                relay.post(
                                        registration,
                                        "/v1/events/sms",
                                        withSenderName(
                                                CloudSMSEvent.body(
                                                        RelayRegistrationPayload.forRelay(
                                                                registration),
                                                        messages.get(id),
                                                        System.currentTimeMillis())),
                                        12_000,
                                        smsTransport,
                                        snapshot.epoch())),
                new CloudSMSUploader.Ledger() {
                    public void settled(String id) throws Exception {
                        if (!current.getAsBoolean()) return;
                        smsStore.remove(id);
                        BridgeLog.debug(
                                "standalone_sms_upload_settled result=" + status.settled(id));
                    }

                    public void rejected(String id) throws Exception {
                        if (!current.getAsBoolean()) return;
                        smsStore.remove(id);
                        status.rejected(id);
                    }
                },
                (error, verdict, attempt, pause) ->
                        smsFailure(status, error, verdict, attempt, pause),
                android.os.SystemClock::elapsedRealtime,
                current);
    }

    /** Looked up per upload, so a long offline queue does not query every contact on each pass. */
    private JSONObject withSenderName(JSONObject event) throws Exception {
        String name = ContactNames.find(this, event.optString("sender"));
        return name.isEmpty() ? event : event.put("sender_name", name);
    }

    private void smsFailure(
            CloudSMSStatus status,
            Throwable smsError,
            CloudSMSUploader.Verdict verdict,
            int attempt,
            long pauseMillis) {
        registrationRecovery.onFailure(smsError, android.os.SystemClock.elapsedRealtime());
        String detail =
                smsError instanceof RelayHTTPException http ? " status=" + http.statusCode() : "";
        if (verdict == CloudSMSUploader.Verdict.DROP) {
            BridgeLog.info("standalone_sms_upload_dropped attempt=" + attempt + detail);
        } else {
            var result = status.retrying();
            BridgeLog.info(
                    "standalone_sms_upload_retry verdict="
                            + verdict.name().toLowerCase(java.util.Locale.ROOT)
                            + " attempt="
                            + attempt
                            + " pause_ms="
                            + pauseMillis
                            + " result="
                            + result
                            + detail);
        }
    }

    private void update(String detail) {
        long now = System.currentTimeMillis();
        if (!notificationGate.shouldPublish(detail, now)) return;
        getSystemService(android.app.NotificationManager.class)
                .notify(BridgeNotification.WATCHDOG_ID, BridgeNotification.status(this, detail));
        notificationGate.published(detail, now);
    }

    @Override
    public void onDestroy() {
        running = false;
        if (instance == this) instance = null;
        START_GATE.destroyed(this);
        standby.close();
        heartbeatWorker.shutdownNow();
        eventWorker.shutdownNow();
        getSharedPreferences("standalone_agent", MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(commandPreferences);
        commandConfiguration.stop();
        smsTransport.configure(null);
        StandaloneWebSocket socket = commandSocket;
        if (socket != null) socket.close();
        worker.shutdownNow();
        commandLanes.stop();
        SIMSlotObserver.stop(this);
        SimSlotJson.stopSignals();
        StandaloneCloudMediaManager.get(this).close();
        BridgeLog.info("standalone_agent_destroyed");
        super.onDestroy();
    }
}
