package moe.dov.telesim.phonecontrol;

import org.json.JSONObject;

import java.util.TreeSet;

/** The body of POST /v1/events/sms; docs/protocol.md lists its fields. */
public final class CloudSMSEventTests {
    public static void main(String[] args) throws Exception {
        var credentials =
                new JSONObject().put("device_id", "phone-1").put("device_secret", "s".repeat(32));
        var row =
                new JSONObject()
                        .put("delivery_id", "android-sms-1")
                        .put("cloud_device_id", "phone-1")
                        .put("sender", "95588")
                        .put("content", "【银行】验证码 123456")
                        .put("sim_slot", "SIM 2")
                        .put("timestamp", "2024-10-27T03:33:20Z")
                        .put("received_at_ms", 1_800_000_000_000L)
                        // Version 0.1.0 also stored the receiving line.
                        .put("sim_number", "+12025550101")
                        .put("sim_carrier", "Carrier")
                        .put("sim_sub_id", 42);
        JSONObject body = CloudSMSEvent.body(credentials, row, 1_800_000_000_500L);
        equal(
                "[content, delivery_id, device_id, device_secret, received_at_ms, sender, sim_slot,"
                        + " timestamp]",
                new TreeSet<>(body.keySet()).toString(),
                "nothing else leaves the phone");
        for (String key :
                new String[] {
                    "delivery_id", "sender", "content", "sim_slot", "timestamp", "received_at_ms"
                }) {
            equal(row.get(key), body.get(key), key);
        }
        row.put("timestamp", "2099-01-01T00:00:00Z");
        equal(
                "2027-01-15T08:00:00.500Z",
                CloudSMSEvent.body(new JSONObject(), row, 1_800_000_000_500L)
                        .getString("timestamp"),
                "a carrier clock running fast is clamped");

        equal(
                "android-sms-56ade2bc830c126252281aee319d5eda590b56518ebcbec623697999554c5b00",
                SMSDeliveryIdentity.id("+8613800000000", "验证码 123456", 1_000L),
                "the ID must not change between versions, or an update sends old SMS again");
        System.out.println("CloudSMSEventTests passed");
    }

    private static void equal(Object expected, Object actual, String label) {
        if (!expected.equals(actual))
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
    }
}
