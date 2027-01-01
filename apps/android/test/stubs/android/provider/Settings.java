package android.provider;

public final class Settings {
    public static final class Secure {
        public static final String ANDROID_ID = "android_id";

        public static String getString(android.content.ContentResolver resolver, String key) {
            return "test-device";
        }
    }
}
