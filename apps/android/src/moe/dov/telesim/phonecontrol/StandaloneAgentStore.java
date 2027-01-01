package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.net.URI;

/** The binding to the user's server, kept in private preferences. */
final class StandaloneAgentStore {
    private static final String FILE = "standalone_agent";
    private static final String REGISTRATION = "registration";
    private static final String LAST_HEARTBEAT = "last_heartbeat";

    private final Context context;
    private final SharedPreferences preferences;

    StandaloneAgentStore(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** Null while the phone is not bound. */
    synchronized JSONObject registration() {
        String encoded = preferences.getString(REGISTRATION, "");
        if (encoded.isEmpty()) return null;
        try {
            return new JSONObject(encoded);
        } catch (Exception error) {
            BridgeLog.error("standalone_registration_corrupt", error);
            return null;
        }
    }

    /** Empty while the phone is not bound. */
    String deviceID() {
        JSONObject value = registration();
        return value == null ? "" : value.optString("device_id");
    }

    synchronized void saveRegistration(JSONObject value) throws Exception {
        validateRegistration(value);
        value.put("android_agent_id", AndroidAgentIdentity.agentID(context));
        preferences.edit().putString(REGISTRATION, value.toString()).apply();
    }

    synchronized void clearRegistration() {
        if (!preferences.edit().remove(REGISTRATION).remove(LAST_HEARTBEAT).commit()) {
            throw new IllegalStateException("registration_clear_failed");
        }
    }

    void recordHeartbeat() {
        preferences.edit().putLong(LAST_HEARTBEAT, System.currentTimeMillis()).apply();
    }

    long lastHeartbeat() {
        return preferences.getLong(LAST_HEARTBEAT, 0L);
    }

    static void validateRegistration(JSONObject value) {
        String deviceID = value.optString("device_id", "").trim();
        String secret = value.optString("device_secret", "");
        if (deviceID.isEmpty() || deviceID.length() > 128)
            throw new IllegalArgumentException("device_id 无效");
        if (secret.length() < 16 || secret.length() > 512)
            throw new IllegalArgumentException("device_secret 无效");
        URI relay = URI.create(value.optString("relay_url", ""));
        if (!"https".equalsIgnoreCase(relay.getScheme())
                || relay.getHost() == null
                || relay.getRawUserInfo() != null) {
            throw new IllegalArgumentException("relay_url 必须是无凭据的 HTTPS 地址");
        }
    }
}
