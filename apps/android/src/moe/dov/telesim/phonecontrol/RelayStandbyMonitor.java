package moe.dov.telesim.phonecontrol;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.function.Consumer;

/** Tells the agent when to look after its connection, also while the phone sleeps. */
final class RelayStandbyMonitor implements AutoCloseable {
    enum Event {
        /** The screen went off or the phone became idle. */
        SCREEN,
        /** The phone is used again. */
        RESUME,
        /** Another network took over; connections through the old one are dead. */
        HANDOVER,
        /** The network works again. */
        RESTORED,
        ALARM,
        /** The server sent something, so the CPU is on anyway. */
        TRAFFIC,
        TICK
    }

    private final Context context;
    private final Consumer<Event> onChange;
    private final PowerManager power;
    private final ConnectivityManager networks;
    private final AlarmManager alarms;
    private final PendingIntent alarm;
    private final RelayNetworkState<Network> path = new RelayNetworkState<>();
    private boolean startedOffline;
    private long scheduled = -1;
    private boolean closed;

    RelayStandbyMonitor(Context context, Consumer<Event> onChange) {
        this.context = context;
        this.onChange = onChange;
        power = context.getSystemService(PowerManager.class);
        networks = context.getSystemService(ConnectivityManager.class);
        alarms = context.getSystemService(AlarmManager.class);
        alarm =
                PendingIntent.getBroadcast(
                        context,
                        0,
                        new Intent(context, StandaloneAgentService.HeartbeatAlarm.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private final BroadcastReceiver screen =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent.getAction();
                    boolean resumed =
                            PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED.equals(action)
                                    ? !power.isDeviceIdleMode()
                                    : !Intent.ACTION_SCREEN_OFF.equals(action);
                    onChange.accept(resumed ? Event.RESUME : Event.SCREEN);
                }
            };

    private final ConnectivityManager.NetworkCallback callback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    if (path.available(network)) onChange.accept(Event.HANDOVER);
                    else if (startedOffline) onChange.accept(Event.RESTORED);
                    startedOffline = false;
                }

                @Override
                public void onLost(Network network) {
                    path.lost(network);
                }

                @Override
                public void onCapabilitiesChanged(
                        Network network, NetworkCapabilities capabilities) {
                    if (path.validated(
                            network,
                            capabilities.hasCapability(
                                    NetworkCapabilities.NET_CAPABILITY_VALIDATED)))
                        onChange.accept(Event.RESTORED);
                }

                @Override
                public void onBlockedStatusChanged(Network network, boolean blocked) {
                    if (path.blocked(network, blocked)) onChange.accept(Event.RESTORED);
                }
            };

    void start() {
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        // Only the system sends these, so the receiver needs no export flag.
        context.registerReceiver(screen, filter);
        startedOffline = networks.getActiveNetwork() == null;
        networks.registerDefaultNetworkCallback(callback, new Handler(Looper.getMainLooper()));
    }

    boolean screenOff() {
        return !power.isInteractive();
    }

    /** Arms the one alarm for this time, in elapsed real time, in place of the previous one. */
    synchronized void schedule(long at) {
        if (closed || scheduled == at) return;
        scheduled = at;
        wake(alarms, Math.max(SystemClock.elapsedRealtime() + 1_000, at), alarm);
    }

    /** On time once the user lets the app run in the background, which needs no permission. */
    static void wake(AlarmManager alarms, long at, PendingIntent operation) {
        int type = AlarmManager.ELAPSED_REALTIME_WAKEUP;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms())
            alarms.setExactAndAllowWhileIdle(type, at, operation);
        else alarms.setAndAllowWhileIdle(type, at, operation);
    }

    @Override
    public synchronized void close() {
        closed = true;
        alarms.cancel(alarm);
        context.unregisterReceiver(screen);
        networks.unregisterNetworkCallback(callback);
    }
}
