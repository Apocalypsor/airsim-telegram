package moe.dov.telesim.phonecontrol;

import org.json.JSONObject;

import java.util.TreeSet;

public final class RelayRegistrationPayloadTests {
    public static void main(String[] args) throws Exception {
        JSONObject stored =
                new JSONObject()
                        .put("device_id", "phone-1")
                        .put("device_secret", "s".repeat(32))
                        .put("relay_url", "https://relay.example")
                        .put("bot_username", "my_sim_bot")
                        .put(
                                "notification_forwarding",
                                new JSONObject().put("webhook", "https://hooks.example/token"))
                        .put("android_agent_id", "android-A")
                        .put("android_device_name", "Xiaomi 13 Pro")
                        .put("android_agent_kind", "standalone");
        JSONObject payload = RelayRegistrationPayload.forRelay(stored);
        equal(
                "[device_id, device_secret]",
                new TreeSet<>(payload.keySet()).toString(),
                "only the credentials");
        equal("phone-1", payload.getString("device_id"), "device_id");
        equal("s".repeat(32), payload.getString("device_secret"), "device_secret");

        // What a sync covers: a new server or new credentials register at once, other fields do
        // not.
        for (String field : new String[] {"relay_url", "device_id", "device_secret"}) {
            JSONObject changed = new JSONObject(stored.toString()).put(field, "changed");
            if (RelayRegistrationPayload.syncKey(stored)
                    .equals(RelayRegistrationPayload.syncKey(changed))) {
                throw new AssertionError(field + " must change the sync key");
            }
        }
        equal(
                RelayRegistrationPayload.syncKey(stored),
                RelayRegistrationPayload.syncKey(
                        new JSONObject(stored.toString()).put("bot_username", "other_bot")),
                "a field the server never reads does not trigger a re-post");
        System.out.println("Relay registration payload tests passed");
    }

    private static void equal(Object expected, Object actual, String label) {
        if (!expected.equals(actual))
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
    }
}
