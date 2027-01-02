package moe.dov.telesim.phonecontrol;

/**
 * When the next heartbeat is due, in elapsed real time. Deadlines belong to one connection
 * configuration, and beats missed while the phone slept are not replayed.
 */
final class RelayHeartbeatSchedule {
    private static final long ACTIVE_MILLIS = 120_000;

    /** Alarms and the radio of a sleeping phone are late; the server gives up after 150 s. */
    private static final long STANDBY_MILLIS = 60_000;

    private static final long QUICK_RETRY_MILLIS = 2_000;
    private long epoch = -1, lastSuccess = -1, retryAt, forcedAt = Long.MAX_VALUE;
    private boolean sleeping, serverCooldown, quickRetryUsed;

    private boolean select(long candidate) {
        if (candidate < epoch) return false;
        if (candidate > epoch) {
            epoch = candidate;
            lastSuccess = -1;
            quickRetryUsed = false;
            forcedAt = Long.MAX_VALUE;
            retryAt = 0;
            serverCooldown = false;
        }
        return true;
    }

    synchronized void screenOff(boolean off) {
        sleeping = off;
    }

    synchronized long deadline(long candidate) {
        if (!select(candidate)) return Long.MAX_VALUE;
        long normal =
                lastSuccess < 0 ? 0 : lastSuccess + (sleeping ? STANDBY_MILLIS : ACTIVE_MILLIS);
        return Math.max(retryAt, Math.min(normal, forcedAt));
    }

    synchronized boolean due(long candidate, long now) {
        return now >= deadline(candidate);
    }

    /** Something changed that makes a beat worthwhile now: the network, or what it reports. */
    synchronized void recover(long candidate, long now) {
        if (!select(candidate)) return;
        if (!serverCooldown) retryAt = 0;
        // Such changes often arrive several at a time.
        forcedAt =
                Math.min(
                        forcedAt,
                        lastSuccess < 0 || now - lastSuccess >= 5_000 ? now : lastSuccess + 5_000);
    }

    synchronized void succeeded(long candidate, long now) {
        if (!select(candidate)) return;
        lastSuccess = now;
        quickRetryUsed = false;
        retryAt = 0;
        serverCooldown = false;
        forcedAt = Long.MAX_VALUE;
    }

    synchronized void failed(long candidate, long now, Exception error) {
        if (!select(candidate)) return;
        boolean answered = error instanceof RelayHTTPException;
        // A beat sent by hand can fail while the server still wants to be left alone.
        if (!answered && serverCooldown && now < retryAt) return;
        long delay = RelayHTTPException.heartbeatRetryDelay(error);
        // After a full interval the normal pause would outlast the server's patience.
        if (!answered
                && !quickRetryUsed
                && lastSuccess >= 0
                && now - lastSuccess >= ACTIVE_MILLIS) {
            delay = QUICK_RETRY_MILLIS;
            quickRetryUsed = true;
        }
        retryAt = Math.max(retryAt, now + delay);
        forcedAt = retryAt;
        serverCooldown = answered;
    }
}
