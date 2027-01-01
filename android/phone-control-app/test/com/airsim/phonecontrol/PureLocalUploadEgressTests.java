package com.airsim.phonecontrol;

import java.net.*;
import java.lang.reflect.*;
import org.json.JSONObject;

public final class PureLocalUploadEgressTests {
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            protected URLConnection openConnection(URL url) {
                return new StandaloneRelayEgressTests.CountingConnection(url);
            }
        } : null);
        Method forwarding = NotificationForwarder.class.getDeclaredMethod("post", String.class,
                String.class, JSONObject.class, String.class, RelayEgressGate.Generation.class);
        forwarding.setAccessible(true);
        RelayEgressGate.shared.disableAndDrain(1000);
        int before = StandaloneRelayEgressTests.sends.get();
        try { post(forwarding); }
        catch (InvocationTargetException error) {
            if (!(error.getCause() instanceof java.io.IOException)) throw error;
        }
        assert before == StandaloneRelayEgressTests.sends.get() : "forwarding bypassed pure-local";
        RelayEgressGate.shared.enableAfterRestore();
        post(forwarding);
        assert before + 1 == StandaloneRelayEgressTests.sends.get();
        assert RelayEgressGate.shared.disableAndDrain(1000);
        System.out.println("PureLocalUploadEgressTests passed");
    }

    private static void post(Method forwarding) throws Exception {
        forwarding.invoke(null, "https://fixture.invalid", "{}", new JSONObject(), "webhook",
                RelayEgressGate.shared.generation());
    }
}
