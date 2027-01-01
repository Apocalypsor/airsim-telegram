package android.os;

public final class Bundle {
    private final java.util.Map<String, Object> values = new java.util.HashMap<>();

    public void putParcelable(String key, Parcelable value) {
        values.put(key, value);
    }

    /** For the untyped extras that phone makers add to broadcasts. */
    public void put(String key, Object value) {
        values.put(key, value);
    }

    public Object get(String key) {
        return values.get(key);
    }

    public Object getParcelable(String key) {
        return values.get(key);
    }

    public boolean containsKey(String key) {
        return values.containsKey(key);
    }
}
