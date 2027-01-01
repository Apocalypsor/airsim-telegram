package com.airsim.phonecontrol;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.net.URI;

/** Private persistent state for the Agent embedded in the standalone APK. */
final class StandaloneAgentStore {
    private static final String FILE = "standalone_agent";
    private static final String REGISTRATION = "registration";
    private static final String LAST_ERROR = "last_error";
    private static final String LAST_HEARTBEAT = "last_heartbeat";
    private static final String LAST_SEEN = "last_seen";

    private final Context context;
    private final SharedPreferences preferences;

    StandaloneAgentStore(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    synchronized JSONObject registration() {
        String encoded = preferences.getString(REGISTRATION, "");
        if (encoded == null || encoded.isBlank()) return null;
        try {
            JSONObject value = new JSONObject(encoded);
            if (normalizeIdentity(value)) {
                preferences.edit().putString(REGISTRATION, value.toString()).apply();
            }
            return value;
        } catch (Exception error) {
            BridgeLog.error("standalone_registration_corrupt", error);
            return null;
        }
    }

    /** Older/direct pairing records omitted the local identity; never let that
     * make every cloud cycle fail in StandaloneCloudMediaManager.identity(). */
    private boolean normalizeIdentity(JSONObject value) throws Exception {
        boolean changed = false;
        if (value.optString("android_agent_id", "").isBlank()) {
            value.put("android_agent_id", AndroidAgentIdentity.agentID(context)); changed = true;
        }
        if (value.optString("android_device_name", "").isBlank()) {
            value.put("android_device_name", AndroidAgentIdentity.deviceName()); changed = true;
        }
        if (value.optString("android_agent_kind", "").isBlank()) {
            value.put("android_agent_kind", RuntimeMode.isStandalone(context) ? "standalone" : "avf");
            changed = true;
        }
        return changed;
    }

    synchronized JSONObject saveRegistration(String encoded) throws Exception {
        JSONObject value = new JSONObject(encoded);
        validateRegistration(value);
        normalizeIdentity(value);
        boolean localMode = value.optBoolean("local_mode", false);
        if (localMode) value.put("cloud_enabled", false);
        if (value.has("device_id")) value.put("device_id", value.optString("device_id", "").trim());
        value.put("relay_url", trimTrailingSlash(value.optString("relay_url", "").trim()));
        preferences.edit().putString(REGISTRATION, value.toString()).remove(LAST_ERROR).apply();
        return value;
    }

    synchronized void clearRegistration() {
        if (!preferences.edit().remove(REGISTRATION).remove(LAST_ERROR).remove(LAST_HEARTBEAT).commit()) {
            throw new IllegalStateException("registration_clear_failed");
        }
    }

    synchronized void restoreSnapshot(String encoded) throws Exception {
        if (encoded == null || encoded.isBlank()) {
            if (!preferences.edit().remove(REGISTRATION).commit()) throw new IllegalStateException("registration_restore_failed");
            return;
        }
        JSONObject value = new JSONObject(encoded);
        validateRegistration(value);
        if (!preferences.edit().putString(REGISTRATION, value.toString()).commit()) {
            throw new IllegalStateException("registration_restore_failed");
        }
    }

    boolean configured() { return configured(registration()); }

    private static boolean configured(JSONObject value) {
        if (value != null && value.optBoolean("local_mode", false)) return true;
        return value != null && !value.optString("device_id", "").isBlank()
                && !value.optString("device_secret", "").isBlank()
                && !value.optString("relay_url", "").isBlank();
    }

    boolean cloudEnabled() { return cloudEnabled(registration()); }

    // Resolve eligibility and recipient from the same snapshot during re-pairing.
    String smsCloudRecipient() {
        JSONObject value = registration();
        return configured(value) && cloudEnabled(value) ? value.optString("device_id") : "";
    }

    private static boolean cloudEnabled(JSONObject value) {
        return !RelayEgressGate.shared.isBlocked() && value != null && !value.optBoolean("local_mode", false)
                && value.optBoolean("cloud_enabled", true);
    }

    synchronized JSONObject setCloudEnabled(boolean enabled) throws Exception {
        if (enabled && RelayEgressGate.shared.isBlocked()) throw new IllegalStateException("纯本地模式禁止云端连接");
        JSONObject value = registration();
        if (value == null) throw new IllegalStateException("尚未完成配对");
        if (enabled && value.optBoolean("local_mode", false)) {
            throw new IllegalArgumentException("本地模式不能启用云端模式");
        }
        value.put("cloud_enabled", enabled);
        return saveRegistration(value.toString());
    }

    void recordSuccess() {
        preferences.edit().putLong(LAST_SEEN, System.currentTimeMillis()).remove(LAST_ERROR).apply();
    }

    void recordHeartbeat() {
        preferences.edit().putLong(LAST_HEARTBEAT, System.currentTimeMillis())
                .putLong(LAST_SEEN, System.currentTimeMillis()).remove(LAST_ERROR).apply();
    }

    void recordError(String error) {
        preferences.edit().putString(LAST_ERROR, DebugRedactor.sanitize(error)).apply();
    }

    String lastError() { return preferences.getString(LAST_ERROR, ""); }
    long lastSeen() { return preferences.getLong(LAST_SEEN, 0L); }
    long lastHeartbeat() { return preferences.getLong(LAST_HEARTBEAT, 0L); }

    JSONObject pushStatus() throws Exception {
        JSONObject registration = registration();
        boolean configured = registration != null;
        boolean localMode = configured && registration.optBoolean("local_mode", false);
        JSONObject result = new JSONObject()
                .put("local_mode", localMode)
                .put("cloud_enabled", !RelayEgressGate.shared.isBlocked() && configured && !localMode
                        && registration.optBoolean("cloud_enabled", true))
                .put("configured", configured)
                .put("last_error", lastError())
                .put("wan_interface", "android-default");
        if (configured) {
            result.put("device_id", registration.optString("device_id", ""));
            result.put("bot_username", registration.optString("bot_username", ""));
            result.put("relay_url", registration.optString("relay_url", ""));
        }
        return result;
    }

    /** The current cloud registration's E2E SMS key, or null (AVF, local mode, or no key yet). */
    static byte[] currentE2EKey(Context context) {
        try {
            return E2EKeyStore.forRegistration(context, new StandaloneAgentStore(context).registration());
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    static void validateRegistration(JSONObject value) throws Exception {
        // Local claim metadata never belongs in the stored or relayed registration.
        value.remove("e2e_key");
        value.remove("pairing_client_id");
        String deviceID = value.optString("device_id", "").trim();
        String secret = value.optString("device_secret", "");
        String relayURL = value.optString("relay_url", "").trim();
        if (deviceID.isEmpty() || deviceID.length() > 128) throw new IllegalArgumentException("device_id 无效");
        if (secret.length() < 16 || secret.length() > 512) throw new IllegalArgumentException("device_secret 无效");
        URI relay = URI.create(relayURL);
        if (!"https".equalsIgnoreCase(relay.getScheme()) || relay.getHost() == null
                || relay.getRawUserInfo() != null) {
            throw new IllegalArgumentException("relay_url 必须是无凭据的 HTTPS 地址");
        }
    }

    private static String trimTrailingSlash(String value) {
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }
}
