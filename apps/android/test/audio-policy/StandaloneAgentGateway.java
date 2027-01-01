package moe.dov.telesim.phonecontrol;

/** Call events are covered by the cloud-call suite. */
final class StandaloneAgentGateway {
    static StandaloneAgentGateway get(android.content.Context context) {
        return new StandaloneAgentGateway();
    }

    void sendCallEvent(org.json.JSONObject event) {}
}
