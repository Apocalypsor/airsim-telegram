package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.os.PowerManager;

/**
 * Keeps the CPU on for a short piece of network work. With the screen off Android stops it between
 * packets, and a three second pause can take minutes.
 */
final class RelayPower implements AutoCloseable {
    private final PowerManager.WakeLock lock;

    private RelayPower(PowerManager.WakeLock lock) {
        this.lock = lock;
    }

    /** Ends by itself after {@code millis}, so a stuck thread cannot drain the battery. */
    static RelayPower hold(Context context, long millis) {
        PowerManager.WakeLock lock =
                context.getSystemService(PowerManager.class)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TeleSIM:relay");
        lock.setReferenceCounted(false);
        lock.acquire(millis);
        return new RelayPower(lock);
    }

    @Override
    public void close() {
        lock.release();
    }
}
