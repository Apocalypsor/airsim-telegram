package com.airsim.phonecontrol;

import android.content.Context;
import org.json.JSONObject;

/** The registration built from POST /v1/pair: three required fields, the bot name kept, nothing of Apple's asked for. */
public final class RegistrationValidationTests {
    private static JSONObject valid() throws Exception {
        return new JSONObject().put("device_id", "phone-1").put("device_secret", "s".repeat(32))
                .put("relay_url", "https://sim.example.com").put("bot_username", "my_sim_bot")
                // Already known here, so the store does not ask Android for them.
                .put("android_agent_id", "android-A").put("android_device_name", "fixture")
                .put("android_agent_kind", "standalone");
    }

    private static void rejects(String field, Object value) throws Exception {
        JSONObject registration = valid();
        if (value == null) registration.remove(field); else registration.put(field, value);
        try { StandaloneAgentStore.validateRegistration(registration); }
        catch (IllegalArgumentException expected) { return; }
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
        JSONObject localOnly = new JSONObject().put("local_mode", true);
        try { StandaloneAgentStore.validateRegistration(localOnly); throw new AssertionError("accepted without a server"); }
        catch (IllegalArgumentException expected) { }

        var store = new StandaloneAgentStore(new Context());
        store.saveRegistration(valid().put("relay_url", "https://sim.example.com/").toString());
        JSONObject saved = store.registration();
        assert "my_sim_bot".equals(saved.getString("bot_username")) : "bot name lost";
        assert "https://sim.example.com".equals(saved.getString("relay_url")) : "trailing slash kept";
        assert store.configured();
        store.clearRegistration();
        assert store.registration() == null && !store.configured() : "unbinding left credentials behind";
        System.out.println("RegistrationValidationTests passed");
    }
}
