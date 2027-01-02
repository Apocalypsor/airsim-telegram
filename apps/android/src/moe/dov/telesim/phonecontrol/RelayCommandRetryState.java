package moe.dov.telesim.phonecontrol;

import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

record RetryDecision(long delayMillis, int failures, String reason) {}

/** Monotonic, shared WSS/HTTP cooldown and cancellable configuration epoch. */
final class RelayCommandRetryState {
    enum Link {
        DETACHED,
        FRESH,
        STALE
    }

    /** The server pings every 10 s; this much silence means the connection is dead. */
    private static final long SILENCE_MILLIS = 50_000;

    private int failures;
    private long failedAt, delay;
    private String scope;
    private long epoch;

    /** Counts the connections given up on purpose, whose errors then mean nothing. */
    private long transport;

    private long serverCooldownUntil, recoveredAt = -1;
    private Closeable socket;

    static Link health(boolean attached, long nowMillis, long heardAtMillis) {
        if (!attached) return Link.DETACHED;
        return nowMillis - heardAtMillis <= SILENCE_MILLIS ? Link.FRESH : Link.STALE;
    }

    /**
     * Whether to drop the connection, or the pause before the next one, and connect right away.
     *
     * @param resumed the phone or its network came back to life
     * @param handover another network took over
     */
    synchronized boolean shouldRecover(
            long candidateEpoch, long nowMillis, Link link, boolean resumed, boolean handover) {
        if (!isCurrent(candidateEpoch)) return false;
        if (!handover) {
            if (link == Link.FRESH || (link == Link.DETACHED && !resumed)) return false;
            // Waking up sends several signals; they must not cancel each other's handshake.
            if (recoveredAt >= 0 && nowMillis - recoveredAt < 5_000) return false;
        }
        recoveredAt = nowMillis;
        return true;
    }

    synchronized long transport() {
        return transport;
    }

    synchronized boolean isCurrent(long candidateEpoch, long candidateTransport) {
        return isCurrent(candidateEpoch) && candidateTransport == transport;
    }

    /** Gives up the current connection or attempt, so the next one starts at once. */
    void abandonTransport(long candidateEpoch, long nowMillis) {
        Closeable old;
        synchronized (this) {
            if (!isCurrent(candidateEpoch)) return;
            transport++;
            old = socket;
            socket = null;
            if (nowMillis >= serverCooldownUntil) reset();
        }
        close(old);
    }

    /** The server just answered another request, so waiting for it longer is pointless. */
    synchronized void serverAnswered(long candidateEpoch, long nowMillis) {
        if (isCurrent(candidateEpoch) && nowMillis >= serverCooldownUntil) delay = 0;
    }

    synchronized RetryDecision failedFor(
            long candidateEpoch,
            long candidateTransport,
            long nowMillis,
            long connectedDurationMillis,
            Throwable error,
            double jitterUnit) {
        if (!isCurrent(candidateEpoch, candidateTransport)) return null;
        return failed(nowMillis, connectedDurationMillis, error, jitterUnit);
    }

    synchronized RetryDecision failed(
            long nowMillis, long connectedDurationMillis, Throwable error, double jitterUnit) {
        if (connectedDurationMillis >= 60_000) failures = 0;
        failures = Math.min(31, failures + 1);
        int tier = Math.min(failures - 1, 5);
        long base = Math.min(60_000L, 3_000L << tier);
        String reason = "network";
        if (error instanceof RelayHTTPException http
                && (http.statusCode() == 429 || http.statusCode() >= 500)) {
            base = Math.min(300_000L, 15_000L << tier);
            reason = "overload";
        } else if (error instanceof WebSocketPeerClose close) {
            reason = close.category();
            if (close.code() == 4001) base = Math.min(300_000L, 60_000L << tier);
        }
        double unit = Double.isFinite(jitterUnit) ? Math.max(0, Math.min(1, jitterUnit)) : 0;
        long next = base + (long) (base * .25 * unit);
        if (error instanceof RelayHTTPException http)
            next = Math.max(next, http.retryAfterMillis());
        // Concurrent WSS and HTTP failures may extend, but never shorten, an existing cooldown.
        next = Math.max(next, remainingMillis(nowMillis));
        // A proxy answers 502 while the server restarts; only these ask the phone to stay away.
        if (error instanceof WebSocketPeerClose
                || (error instanceof RelayHTTPException http
                        && (http.statusCode() == 429 || http.retryAfterMillis() > 0)))
            serverCooldownUntil = Math.max(serverCooldownUntil, nowMillis + next);
        failedAt = nowMillis;
        delay = next;
        return new RetryDecision(next, failures, reason);
    }

    synchronized long remainingMillis(long nowMillis) {
        if (delay == 0) return 0;
        if (nowMillis < failedAt) return delay;
        long elapsed = nowMillis - failedAt;
        return elapsed < 0 || elapsed >= delay ? 0 : delay - elapsed;
    }

    synchronized void reset() {
        failures = 0;
        delay = 0;
        failedAt = 0;
        serverCooldownUntil = 0;
    }

    synchronized long configure(String nextScope) {
        if (!Objects.equals(scope, nextScope)) {
            scope = nextScope;
            epoch++;
            reset();
            recoveredAt = -1;
            Closeable old = socket;
            socket = null;
            close(old);
        }
        return epoch;
    }

    synchronized boolean isCurrent(long candidate) {
        return scope != null && candidate == epoch;
    }

    synchronized boolean attach(long candidate, Closeable next) {
        return attach(candidate, transport, next);
    }

    synchronized boolean attach(long candidate, long candidateTransport, Closeable next) {
        if (!isCurrent(candidate, candidateTransport)) {
            close(next);
            return false;
        }
        socket = next;
        return true;
    }

    private static void close(Closeable value) {
        if (value != null)
            try {
                value.close();
            } catch (Exception ignored) {
            }
    }

    static boolean validAgentID(String value) {
        if (value == null
                || value.isEmpty()
                || !value.equals(value.strip())
                || value.getBytes(StandardCharsets.UTF_8).length > 128) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 32 || c == 127) return false;
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    return false;
            } else if (Character.isLowSurrogate(c)) return false;
        }
        return true;
    }
}
