package moe.dov.telesim.phonecontrol;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Keeps call events for the tests. Their way to the server is covered by the cloud-call suite. */
final class StandaloneAgentGateway {
    static final BlockingQueue<org.json.JSONObject> SENT = new LinkedBlockingQueue<>();

    static StandaloneAgentGateway get(android.content.Context context) {
        return new StandaloneAgentGateway();
    }

    void sendCallEvent(org.json.JSONObject event) {
        SENT.add(event);
    }
}
