package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/** Stable, non-secret metadata used to distinguish paired Android Agent instances. */
public final class AndroidAgentIdentity {
    /**
     * Not the current package name: the server takes a phone with another ID for a new one, so the
     * ID must survive renaming the app.
     */
    private static final String ID_SCOPE = "moe.dov.telesim:";

    private AndroidAgentIdentity() {}

    public static String agentID(Context context) {
        String androidID =
                Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        String source = ID_SCOPE + (androidID == null ? "unknown" : androidID);
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder value = new StringBuilder("android-");
            for (int index = 0; index < 12; index++) {
                value.append(String.format(Locale.ROOT, "%02x", digest[index]));
            }
            return value.toString();
        } catch (Exception ignored) {
            return "android-" + Integer.toUnsignedString(source.hashCode(), 16);
        }
    }

    public static String deviceName() {
        String manufacturer = clean(Build.MANUFACTURER);
        String model = clean(Build.MODEL);
        if (manufacturer.isEmpty()) return model;
        if (model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return model;
        }
        return (manufacturer + " " + model).trim();
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
