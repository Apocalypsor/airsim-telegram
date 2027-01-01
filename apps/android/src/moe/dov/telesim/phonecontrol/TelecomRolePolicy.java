package moe.dov.telesim.phonecontrol;

public final class TelecomRolePolicy {
    private TelecomRolePolicy() {}

    public static boolean requiresDialerRole(String action) {
        if (action == null) return false;
        return switch (action) {
            case "dial", "answer", "reject", "end", "dtmf" -> true;
            default -> false;
        };
    }
}
