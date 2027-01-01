package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.content.SharedPreferences;

public final class AppConfig {
    private static final String FILE = "control";

    private AppConfig() {}

    public static String callAudioVolumeSelection(Context context) {
        var prefs = preferences(context);
        String value = prefs.getString("call_audio_volume", "auto");
        String normalized = LocalOutputMuteController.normalizeSelection(value);
        if (!normalized.equals(value))
            prefs.edit().putString("call_audio_volume", normalized).apply();
        return normalized;
    }

    public static void setCallAudioVolumeSelection(Context context, String value) {
        preferences(context)
                .edit()
                .putString("call_audio_volume", LocalOutputMuteController.normalizeSelection(value))
                .apply();
    }

    static String callAudioVolumePolicy(Context context) {
        if (handsfreeRoute(context) == HandsfreeHello.Route.MIXED) return "isolate_local";
        return LocalOutputMuteController.remotePolicy(
                callAudioVolumeSelection(context),
                android.os.Build.MANUFACTURER,
                android.os.Build.MODEL);
    }

    private static final String MIXED_UPLINK = "virtual_handsfree_mixed_uplink_v1";

    static boolean supportsMixedUplink(Context context) {
        boolean debug =
                (context.getApplicationInfo().flags
                                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)
                        != 0;
        return HandsfreeHello.Route.supportsMixed(
                android.os.Build.VERSION.SDK_INT, android.os.Build.MODEL, debug);
    }

    static HandsfreeHello.Route handsfreeRoute(Context context) {
        // Older volume/isolation preferences must never opt a phone into microphone mute.
        boolean optedIn = preferences(context).getBoolean(MIXED_UPLINK, false);
        if (!optedIn) return HandsfreeHello.Route.SYSTEM;
        return HandsfreeHello.Route.select(
                supportsMixedUplink(context), virtualHandsfree(context), optedIn);
    }

    static void mixedUplink(Context context, boolean enabled) {
        preferences(context)
                .edit()
                .putBoolean(
                        MIXED_UPLINK,
                        enabled && virtualHandsfree(context) && supportsMixedUplink(context))
                .apply();
    }

    static boolean virtualHandsfree(Context context) {
        return android.os.Build.VERSION.SDK_INT >= 33
                && preferences(context).getBoolean("virtual_handsfree", false);
    }

    static void virtualHandsfree(Context context, boolean enabled) {
        var editor = preferences(context).edit().putBoolean("virtual_handsfree", enabled);
        if (!enabled) editor.remove(MIXED_UPLINK);
        editor.apply();
    }

    public static boolean debugEnabled(Context context) {
        return preferences(context).getBoolean("debug_enabled", true);
    }

    public static void setDebugEnabled(Context context, boolean enabled) {
        preferences(context).edit().putBoolean("debug_enabled", enabled).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }
}
