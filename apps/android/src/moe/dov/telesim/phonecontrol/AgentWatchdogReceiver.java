package moe.dov.telesim.phonecontrol;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/**
 * Brings the agent back after Android or a battery manager killed the whole process. Nothing inside
 * a dead process can notice that, so the check is an alarm: Android keeps it and starts a new
 * process to deliver it. "Force stop" in the system settings cancels it, which is how the user
 * turns the agent off.
 */
public final class AgentWatchdogReceiver extends BroadcastReceiver {
    /** How long the agent can stay dead. Shorter would cost battery for a rare event. */
    private static final long INTERVAL_MILLIS = 15 * 60_000L;

    /** Arms the next check in place of the previous one; alarms do not survive a reboot. */
    static void schedule(Context context) {
        PendingIntent check =
                PendingIntent.getBroadcast(
                        context,
                        0,
                        new Intent(context, AgentWatchdogReceiver.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        int type = AlarmManager.ELAPSED_REALTIME_WAKEUP;
        long at = SystemClock.elapsedRealtime() + INTERVAL_MILLIS;
        // Needs no permission once the user lets the app run in the background.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(type, at, check);
        } else {
            alarms.setAndAllowWhileIdle(type, at, check);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        schedule(context);
        if (StandaloneAgentService.start(context)) return;
        BridgeLog.info("agent_watchdog_restart_refused");
        BridgeNotification.showAgentStopped(context);
    }
}
