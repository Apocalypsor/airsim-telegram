package moe.dov.telesim.phonecontrol;

public final class AgentCommand {
    public final String id;
    public final String action;
    public final String callId;
    public final String number;
    public final String message;

    /** SIM chosen in Telegram for this call or message; empty keeps the app default. */
    public final String simAccount;

    AgentCommand(String id, String action, String callId, String number) {
        this(id, action, callId, number, "", "");
    }

    AgentCommand(
            String id,
            String action,
            String callId,
            String number,
            String message,
            String simAccount) {
        this.id = id;
        this.action = action;
        this.callId = callId;
        this.number = number;
        this.message = message;
        this.simAccount = simAccount;
    }

    public boolean isSupported() {
        return !id.isEmpty()
                && switch (action) {
                    case "answer", "reject", "end", "dial", "dtmf", "send_sms" -> true;
                    default -> false;
                };
    }
}
