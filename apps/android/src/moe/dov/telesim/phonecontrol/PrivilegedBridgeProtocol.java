package moe.dov.telesim.phonecontrol;

import java.util.regex.Pattern;

final class PrivilegedBridgeProtocol {
    static final String DESCRIPTOR = "moe.dov.telesim.phonecontrol.IPrivilegedBridge";
    static final int TRANSACTION_START_BRIDGE = 1;
    static final int TRANSACTION_STATUS = 2;
    static final int TRANSACTION_ENSURE_DIALER_ROLE = 4;
    static final int TRANSACTION_AUDIO_SNAPSHOT = 5;
    static final int TRANSACTION_SEND_SMS = 6;
    static final int TRANSACTION_RECENT_SMS = 7;
    static final int TRANSACTION_RESOLVE_SMS_SUBSCRIPTION = 9;
    static final int TRANSACTION_SEND_SMS_CONFIRMED = 11;
    static final int TRANSACTION_RENEW_ISOLATION_LEASE = 12;
    static final int TRANSACTION_RESOLVE_SIM_METADATA = 13;
    static final int TRANSACTION_HANDSFREE_PERMIT = 14;
    static final int TRANSACTION_SET_LOCAL_OUTPUT_MUTED = 15;
    static final int STREAM_VOICE_CALL = 0;
    private static final String DIALER_ROLE = "android.app.role.DIALER";
    private static final Pattern PACKAGE_NAME =
            Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");

    private PrivilegedBridgeProtocol() {}

    static boolean supportsUid(int uid) {
        return uid == 0 || uid == 2000;
    }

    static String[] dialerRoleGrantCommand(String packageName) {
        requirePackageName(packageName);
        return new String[] {"cmd", "role", "add-role-holder", DIALER_ROLE, packageName};
    }

    static String[] dialerRoleQueryCommand() {
        return new String[] {"cmd", "role", "get-role-holders", DIALER_ROLE};
    }

    static boolean isDialerRoleHolder(String output, String packageName) {
        requirePackageName(packageName);
        if (output == null) return false;
        for (String line : output.split("\\R")) {
            if (packageName.equals(line.trim())) return true;
        }
        return false;
    }

    private static void requirePackageName(String packageName) {
        if (packageName == null || !PACKAGE_NAME.matcher(packageName).matches()) {
            throw new IllegalArgumentException("package name is invalid");
        }
    }
}
