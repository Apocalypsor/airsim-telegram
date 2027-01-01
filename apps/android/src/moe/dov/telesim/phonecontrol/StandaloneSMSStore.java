package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.content.SharedPreferences;

import moe.dov.telesim.phonecontrol.SMSNotificationFallback.Line;
import moe.dov.telesim.phonecontrol.SMSNotificationFallback.Receipt;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Durable queue of received SMS for the bound server, and the receipts that recognise a replay. */
final class StandaloneSMSStore {
    private static final String FILE = "standalone_sms";
    private static final String RECORDS = "records";
    private static final String RECEIPTS = "notification_receipts_v1";
    private static final String RECENT_IDS = "recent_delivery_ids";
    private static final int MAX_RECORDS = 512;
    private static final Object LOCK = new Object();
    private final SharedPreferences preferences;

    StandaloneSMSStore(Context context) {
        preferences =
                context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /**
     * Queues a message for {@code deviceID}; while that is empty no server is bound and the message
     * is only remembered. True when the queue changed: a new message, or a better sender or SIM for
     * a waiting one.
     */
    boolean ingest(JSONObject event, String deviceID, long now) throws Exception {
        synchronized (LOCK) {
            String id = event.getString("delivery_id");
            boolean nativeSMS = "native".equals(event.getString("sms_source"));
            Line line = line(event);
            long receivedAt = event.getLong("sms_received_at");
            String sender = event.getString("sender");
            String content = event.getString("content");
            String fingerprint = SMSNotificationFallback.fingerprint(sender, content);
            List<Receipt> receipts = receipts(now);
            List<Receipt> exact = new ArrayList<>();
            for (Receipt receipt : receipts) if (receipt.contains(id)) exact.add(receipt);
            // Delivery IDs omit the receiving line. Never use a conflicting known
            // subscription or number, even if both observations say SIM 1.
            List<Receipt> compatible = new ArrayList<>();
            for (Receipt receipt : exact)
                if (line.compatible(receipt.line())) compatible.add(receipt);
            Receipt linked = null;
            if (compatible.size() == 1) linked = compatible.get(0);
            else if (compatible.size() > 1) {
                for (Receipt receipt : compatible)
                    if (line.equals(receipt.line())) {
                        if (linked != null) {
                            linked = null;
                            break;
                        }
                        linked = receipt;
                    }
            } else {
                linked =
                        SMSNotificationFallback.match(
                                receipts,
                                nativeSMS,
                                fingerprint,
                                receivedAt,
                                line,
                                sender,
                                content);
            }
            // A persisted random alias keeps conflicting SIMs separate without exposing
            // the slot in a reversible delivery-ID suffix to the server.
            String canonical =
                    linked != null
                            ? linked.canonicalID()
                            : exact.isEmpty()
                                    ? id
                                    : "android-sms-"
                                            + java.util
                                                    .UUID
                                                    .randomUUID()
                                                    .toString()
                                                    .replace("-", "");

            SMSRecentDeliveryIDs recent = recentIDs();
            JSONArray records = records(recent);
            JSONObject waiting = null;
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.getJSONObject(i);
                if (canonical.equals(record.getString("delivery_id"))) waiting = record;
            }
            boolean changed = false;
            if (waiting != null) {
                if (!line.slot().isEmpty() && waiting.optString("sim_slot").isEmpty()) {
                    waiting.put("sim_slot", line.slot());
                    changed = true;
                }
                // A notification may only have shown the carrier's name.
                if (nativeSMS && linked != null && !sender.equals(waiting.optString("sender"))) {
                    waiting.put("sender", sender);
                    changed = true;
                }
            } else if (linked == null && !recent.contains(canonical)) {
                if (deviceID.isEmpty()) recent.remember(canonical);
                else {
                    records.put(
                            new JSONObject()
                                    .put("delivery_id", canonical)
                                    .put("cloud_device_id", deviceID)
                                    .put("sender", sender)
                                    .put("content", content)
                                    .put("sim_slot", line.slot())
                                    .put("timestamp", event.getString("timestamp"))
                                    .put("received_at_ms", receivedAt));
                    changed = true;
                }
            }

            if (!fingerprint.isEmpty()
                    && receivedAt >= now - SMSNotificationFallback.RETAIN_MS
                    && receivedAt <= now + 5_000) {
                if (linked != null) receipts.remove(linked);
                receipts.add(
                        new Receipt(
                                canonical,
                                nativeSMS ? id : linked == null ? "" : linked.nativeID(),
                                nativeSMS ? linked == null ? "" : linked.notificationID() : id,
                                fingerprint,
                                linked == null ? receivedAt : linked.receivedAt(),
                                now,
                                linked == null ? line : linked.line().fillingFrom(line)));
                while (receipts.size() > SMSNotificationFallback.MAX_RECENT) receipts.remove(0);
            }
            if (!id.equals(canonical)) recent.remember(id);
            while (records.length() > MAX_RECORDS) {
                recent.remember(records.getJSONObject(0).getString("delivery_id"));
                records.remove(0);
            }
            // Alias binding and queue mutation must survive or fail together.
            save(edit(records, recent).putString(RECEIPTS, encode(receipts).toString()));
            return changed;
        }
    }

    /** Oldest first. Messages that arrived under another binding stay out of this one. */
    List<JSONObject> pending(String deviceID) throws Exception {
        synchronized (LOCK) {
            List<JSONObject> pending = new ArrayList<>();
            JSONArray records = records(recentIDs());
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.getJSONObject(i);
                if (deviceID.equals(record.optString("cloud_device_id"))) pending.add(record);
            }
            return pending;
        }
    }

    /** The server has the message, or refused it for good. Its ID stays, to recognise a replay. */
    void remove(String id) throws Exception {
        synchronized (LOCK) {
            SMSRecentDeliveryIDs recent = recentIDs();
            JSONArray records = records(recent);
            for (int i = 0; i < records.length(); i++) {
                if (!id.equals(records.getJSONObject(i).getString("delivery_id"))) continue;
                records.remove(i);
                recent.remember(id);
                save(edit(records, recent));
                return;
            }
        }
    }

    /**
     * Version 0.1.0 kept delivered messages as flagged rows; of those, only the IDs still matter.
     */
    private JSONArray records(SMSRecentDeliveryIDs recent) throws Exception {
        JSONArray stored = new JSONArray(preferences.getString(RECORDS, "[]"));
        JSONArray waiting = new JSONArray();
        for (int i = 0; i < stored.length(); i++) {
            JSONObject record = stored.getJSONObject(i);
            if (record.optBoolean("cloud_sent") || record.optBoolean("cloud_rejected")) {
                recent.remember(record.getString("delivery_id"));
            } else waiting.put(record);
        }
        return waiting;
    }

    private SMSRecentDeliveryIDs recentIDs() throws Exception {
        JSONArray encoded = new JSONArray(preferences.getString(RECENT_IDS, "[]"));
        List<String> values = new ArrayList<>();
        for (int i = 0; i < encoded.length(); i++) values.add(encoded.getString(i));
        return new SMSRecentDeliveryIDs(values);
    }

    private List<Receipt> receipts(long now) throws Exception {
        JSONArray values = new JSONArray(preferences.getString(RECEIPTS, "[]"));
        List<Receipt> result = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.getJSONObject(i);
            long saved = value.getLong("saved");
            if (saved < now - SMSNotificationFallback.RETAIN_MS || saved > now + 5_000) continue;
            result.add(
                    new Receipt(
                            value.getString("canonical"),
                            value.optString("native"),
                            value.optString("notification"),
                            value.getString("fingerprint"),
                            value.getLong("received"),
                            saved,
                            new Line(
                                    value.optString("sim"),
                                    value.optInt("sub_id", -1),
                                    value.optString("number_hash"))));
        }
        return result;
    }

    private static JSONArray encode(List<Receipt> receipts) throws Exception {
        JSONArray values = new JSONArray();
        for (Receipt receipt : receipts)
            values.put(
                    new JSONObject()
                            .put("canonical", receipt.canonicalID())
                            .put("native", receipt.nativeID())
                            .put("notification", receipt.notificationID())
                            .put("fingerprint", receipt.fingerprint())
                            .put("received", receipt.receivedAt())
                            .put("saved", receipt.savedAt())
                            .put("sim", receipt.line().slot())
                            .put("sub_id", receipt.line().subID())
                            .put("number_hash", receipt.line().numberHash()));
        return values;
    }

    private static Line line(JSONObject event) throws Exception {
        String number = SMSNotificationFallback.lineNumberKey(event.optString("sim_number"));
        return new Line(
                SMSNotificationFallback.slot(event.optString("sim_slot")),
                event.optInt("sim_sub_id", -1),
                SMSNotificationFallback.fingerprint("sim", number));
    }

    private SharedPreferences.Editor edit(JSONArray records, SMSRecentDeliveryIDs recent) {
        return preferences
                .edit()
                .putString(RECORDS, records.toString())
                .putString(RECENT_IDS, new JSONArray(recent.snapshot()).toString());
    }

    private static void save(SharedPreferences.Editor editor) {
        if (!editor.commit()) throw new IllegalStateException("无法保存接收短信");
    }
}
