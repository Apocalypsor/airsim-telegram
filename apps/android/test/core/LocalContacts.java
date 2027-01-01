package moe.dov.telesim.phonecontrol;

import android.content.Context;

/** Contacts provider boundary: answers, fails or hangs as the test asks. */
final class LocalContacts {
    static java.util.concurrent.Callable<String> provider;
    static final java.util.concurrent.atomic.AtomicInteger queries =
            new java.util.concurrent.atomic.AtomicInteger();

    static String name(Context context, String number) {
        queries.incrementAndGet();
        try {
            return provider.call();
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
