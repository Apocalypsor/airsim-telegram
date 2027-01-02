package moe.dov.telesim.phonecontrol;

import android.content.Context;

import org.json.JSONObject;

/** The registration built from POST /v1/pair: three required fields, and the bot name kept. */
public final class RegistrationValidationTests {
    private static JSONObject valid() throws Exception {
        return new JSONObject()
                .put("device_id", "phone-1")
                .put("device_secret", "s".repeat(32))
                .put("relay_url", "https://sim.example.com")
                .put("bot_username", "my_sim_bot");
    }

    private static void rejects(String field, Object value) throws Exception {
        JSONObject registration = valid();
        if (value == null) registration.remove(field);
        else registration.put(field, value);
        try {
            StandaloneAgentStore.validateRegistration(registration);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("accepted " + field + "=" + value);
    }

    public static void main(String[] args) throws Exception {
        StandaloneAgentStore.validateRegistration(valid());
        rejects("device_id", null);
        rejects("device_id", "x".repeat(129));
        rejects("device_secret", null);
        rejects("device_secret", "short");
        rejects("relay_url", null);
        rejects("relay_url", "http://sim.example.com");
        rejects("relay_url", "https://user:pass@sim.example.com");

        var store = new StandaloneAgentStore(new Context());
        assert store.registration() == null && store.deviceID().isEmpty() : "bound before pairing";
        store.saveRegistration(valid());
        JSONObject saved = store.registration();
        assert "my_sim_bot".equals(saved.getString("bot_username")) : "bot name lost";
        assert "phone-1".equals(store.deviceID()) : "device ID lost";
        String agent = saved.getString("android_agent_id");
        assert !agent.isEmpty() : "the server needs an agent ID";
        assert agent.equals(AndroidAgentIdentity.agentID(new Context("moe.dov.renamed")))
                : "renaming the app would make the server show the same phone twice";
        store.recordHeartbeat();
        store.clearRegistration();
        assert store.registration() == null && store.lastHeartbeat() == 0
                : "unbinding left the binding behind";
        System.out.println("RegistrationValidationTests passed");
    }
}
