package moe.dov.telesim.phonecontrol;

import org.json.JSONObject;

/** One /v1/events/sms body. */
final class CloudSMSEvent {
    private CloudSMSEvent() {}

    static JSONObject body(JSONObject credentials, JSONObject message, long now) throws Exception {
        return credentials
                .put("delivery_id", message.getString("delivery_id"))
                .put("sender", message.optString("sender"))
                .put("content", message.optString("content"))
                .put("sim_slot", message.optString("sim_slot"))
                .put(
                        "timestamp",
                        CloudSMSUploader.uploadTimestamp(message.optString("timestamp"), now))
                // The carrier's timestamp may predate delivery by hours even for a brand-new SMS.
                .put("received_at_ms", message.optLong("received_at_ms"));
    }
}
