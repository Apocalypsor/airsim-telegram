package android.content;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Preferences that live as long as the test, and can refuse to save. */
public final class MemoryPreferences implements SharedPreferences {
    public static boolean failCommit;
    private final Map<String, Object> values = new HashMap<>();

    @SuppressWarnings("unchecked")
    private <T> T read(String key, T fallback) {
        return (T) values.getOrDefault(key, fallback);
    }

    @Override
    public Map<String, ?> getAll() {
        return new HashMap<>(values);
    }

    @Override
    public String getString(String key, String fallback) {
        return read(key, fallback);
    }

    @Override
    public Set<String> getStringSet(String key, Set<String> fallback) {
        return read(key, fallback);
    }

    @Override
    public int getInt(String key, int fallback) {
        return read(key, fallback);
    }

    @Override
    public long getLong(String key, long fallback) {
        return read(key, fallback);
    }

    @Override
    public float getFloat(String key, float fallback) {
        return read(key, fallback);
    }

    @Override
    public boolean getBoolean(String key, boolean fallback) {
        return read(key, fallback);
    }

    @Override
    public boolean contains(String key) {
        return values.containsKey(key);
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) {}

    @Override
    public void unregisterOnSharedPreferenceChangeListener(
            OnSharedPreferenceChangeListener listener) {}

    @Override
    public Editor edit() {
        return new Changes();
    }

    private final class Changes implements Editor {
        private final Map<String, Object> written = new HashMap<>();
        private final Set<String> removed = new HashSet<>();
        private boolean cleared;

        private Editor put(String key, Object value) {
            written.put(key, value);
            return this;
        }

        @Override
        public Editor putString(String key, String value) {
            return put(key, value);
        }

        @Override
        public Editor putStringSet(String key, Set<String> value) {
            return put(key, value);
        }

        @Override
        public Editor putInt(String key, int value) {
            return put(key, value);
        }

        @Override
        public Editor putLong(String key, long value) {
            return put(key, value);
        }

        @Override
        public Editor putFloat(String key, float value) {
            return put(key, value);
        }

        @Override
        public Editor putBoolean(String key, boolean value) {
            return put(key, value);
        }

        @Override
        public Editor remove(String key) {
            removed.add(key);
            return this;
        }

        @Override
        public Editor clear() {
            cleared = true;
            return this;
        }

        @Override
        public void apply() {
            if (cleared) values.clear();
            values.keySet().removeAll(removed);
            values.putAll(written);
        }

        @Override
        public boolean commit() {
            if (failCommit) return false;
            apply();
            return true;
        }
    }
}
