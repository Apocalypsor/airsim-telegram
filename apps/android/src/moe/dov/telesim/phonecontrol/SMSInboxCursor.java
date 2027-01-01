package moe.dov.telesim.phonecontrol;

/** Persisted high-water mark; failed rows remain retryable. */
final class SMSInboxCursor {
    private long lastID;

    SMSInboxCursor(long lastID) {
        this.lastID = lastID;
    }

    void processed(long rowID) {
        lastID = Math.max(lastID, rowID);
    }

    long value() {
        return lastID;
    }
}
