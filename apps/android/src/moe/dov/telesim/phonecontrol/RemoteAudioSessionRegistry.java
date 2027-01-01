package moe.dov.telesim.phonecontrol;

/** Tracks whether a remote PCM owner has actually completed its handshake. */
public final class RemoteAudioSessionRegistry {
    private static final java.util.Set<Object> cloud =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    private RemoteAudioSessionRegistry() {}

    public static synchronized void setCloud(Object owner, boolean active, String confirmedCall) {
        if (owner == null) return;
        if (active) {
            cloud.add(owner);
            RemoteCallAudioScope.SHARED.bind(owner, confirmedCall);
            RemoteCallHangupGuard.ownerBound(confirmedCall);
        } else {
            cloud.remove(owner);
            String releasedCall = RemoteCallAudioScope.SHARED.release(owner);
            if (releasedCall != null) RemoteCallHangupGuard.ownerLost(releasedCall);
        }
        TeleSIMInCallService.refreshAudioPolicy();
    }

    public static synchronized String diagnostic() {
        return "cloud_sessions=" + cloud.size();
    }

    public static synchronized boolean active() {
        return !cloud.isEmpty();
    }

    public static void ownCall(Object owner, String confirmedCall) {
        RemoteCallAudioScope.SHARED.bind(owner, confirmedCall);
        RemoteCallHangupGuard.ownerBound(confirmedCall);
        TeleSIMInCallService.refreshAudioPolicy();
    }

    public static void releaseCall(Object owner) {
        String releasedCall = RemoteCallAudioScope.SHARED.release(owner);
        if (releasedCall != null) RemoteCallHangupGuard.ownerLost(releasedCall);
        TeleSIMInCallService.refreshAudioPolicy();
    }

    static synchronized boolean ownsCall(String callID) {
        return RemoteCallAudioScope.SHARED.ownsCall(callID);
    }

    static synchronized boolean ownsCall(java.util.List<String> calls) {
        return active() && RemoteCallAudioScope.SHARED.owns(calls);
    }

    static synchronized void resetForTests() {
        cloud.clear();
    }
}
