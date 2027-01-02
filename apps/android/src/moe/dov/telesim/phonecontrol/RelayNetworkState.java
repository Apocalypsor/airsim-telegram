package moe.dov.telesim.phonecontrol;

import java.util.Objects;

/**
 * Turns the callbacks for the default network into "another one took over" and "it works again". A
 * late loss of the old Wi-Fi must not count against the mobile network that replaced it.
 */
final class RelayNetworkState<T> {
    private T current;
    private boolean seen, blocked, valid, lostValidation;

    /** True when this network replaces an earlier one. */
    boolean available(T network) {
        if (Objects.equals(current, network)) return false;
        boolean changed = seen;
        seen = true;
        current = network;
        blocked = valid = lostValidation = false;
        return changed;
    }

    void lost(T network) {
        if (Objects.equals(current, network)) current = null;
    }

    /** True when Android lifts its block. */
    boolean blocked(T network, boolean value) {
        if (!Objects.equals(current, network)) return false;
        boolean restored = blocked && !value;
        blocked = value;
        return restored;
    }

    /** True when the network reaches the internet again after it did not. */
    boolean validated(T network, boolean value) {
        if (!Objects.equals(current, network)) return false;
        if (valid && !value) lostValidation = true;
        boolean restored = value && lostValidation && !blocked;
        valid = value;
        if (value) lostValidation = false;
        return restored;
    }
}
