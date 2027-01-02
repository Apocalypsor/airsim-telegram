package android.content;

public final class Context {
    public android.telephony.TelephonyManager manager = new android.telephony.TelephonyManager(-1);
    private final SharedPreferences preferences = new MemoryPreferences();

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return preferences;
    }

    public <T> T getSystemService(Class<T> type) {
        return type.cast(manager);
    }
}
