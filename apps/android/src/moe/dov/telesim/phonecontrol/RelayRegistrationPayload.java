package moe.dov.telesim.phonecontrol;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The registration fields the server reads. Nothing else in the stored registration leaves the
 * phone.
 */
final class RelayRegistrationPayload {
    static final String[] FIELDS = {"device_id", "device_secret"};

    private RelayRegistrationPayload() {}

    /**
     * What one sync covers: the payload and the Relay it went to, so a new Relay URL re-registers
     * at once.
     */
    static String syncKey(JSONObject stored) {
        StringBuilder key = new StringBuilder(stored.optString("relay_url", ""));
        for (String field : FIELDS) key.append('\n').append(stored.optString(field, ""));
        return key.toString();
    }

    static JSONObject forRelay(JSONObject stored) throws JSONException {
        JSONObject payload = new JSONObject();
        for (String field : FIELDS) {
            if (stored.has(field)) payload.put(field, stored.get(field));
        }
        return payload;
    }
}
