package moe.dov.telesim.phonecontrol;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Contact names for events sent to the server. A missing name is normal; a stuck provider must not
 * hold an event.
 */
final class ContactNames {
    private static final long WAIT_MILLIS = 300;
    private static FutureTask<String> stuck;

    private ContactNames() {}

    /**
     * The contact's name, or "" without permission, without a match, or when the provider is slow.
     */
    static synchronized String find(Context context, String number) {
        // PhoneLookup maps letters to keypad digits, so an alphanumeric sender could match a
        // stranger.
        if (number == null || !number.matches("\\+?[0-9 ()-]{3,}")) return "";
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return "";
        // Only the first event pays the wait; later ones skip the lookup until the provider
        // answers.
        if (stuck != null && !stuck.isDone()) return "";
        stuck = null;
        FutureTask<String> lookup = new FutureTask<>(() -> LocalContacts.name(context, number));
        Thread worker = new Thread(lookup, "TeleSIMContactLookup");
        worker.setDaemon(true);
        worker.start();
        try {
            String name = lookup.get(WAIT_MILLIS, TimeUnit.MILLISECONDS);
            return name.equals(number) ? "" : name;
        } catch (java.util.concurrent.TimeoutException slow) {
            stuck = lookup;
            BridgeLog.info("contact_lookup_slow");
        } catch (java.util.concurrent.ExecutionException failed) {
            BridgeLog.info(
                    "contact_lookup_failed type=" + failed.getCause().getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return "";
    }
}
