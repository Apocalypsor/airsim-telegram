package moe.dov.telesim.phonecontrol;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

public final class BridgeNotification {
    public static final String CHANNEL = "telesim_bridge_status";
    public static final String GROUP = "telesim_services";
    private static final String CALL_CHANNEL = "telesim_incoming_calls_v2";
    public static final int WATCHDOG_ID = 5071;
    private static final int CALL_ID = 5072;

    private BridgeNotification() {}

    public static void createChannel(Context context) {
        NotificationChannel channel =
                new NotificationChannel(CHANNEL, "TeleSIM 通话桥", NotificationManager.IMPORTANCE_LOW);
        channel.setSound(null, null);
        channel.enableVibration(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    private static void createCallChannel(Context context) {
        NotificationChannel channel =
                new NotificationChannel(
                        CALL_CHANNEL, "TeleSIM 来电（全屏）", NotificationManager.IMPORTANCE_MAX);
        // Telegram rings. Android still needs a visible, actionable call
        // surface when the phone is locked.
        channel.setSound(null, null);
        channel.enableVibration(false);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    /** No preferences, SIM lookup, or action construction before FGS promotion. */
    public static Notification startup(Context context, String detail) {
        createChannel(context);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("TeleSIM 通话桥")
                .setContentText(detail)
                .setGroup(GROUP)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
    }

    public static Notification status(Context context, String detail) {
        createChannel(context);
        PendingIntent open =
                PendingIntent.getActivity(
                        context,
                        0,
                        new Intent(context, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle("TeleSIM 通话桥")
                .setContentText(detail)
                .setSubText("默认卡：" + DefaultCallAccount.selectedLabel(context))
                .setContentIntent(open)
                .setGroup(GROUP)
                .addAction(
                        android.R.drawable.ic_menu_manage,
                        "切换默认卡",
                        CallNotificationActionReceiver.switchSimIntent(context))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    public static void notifyStatus(Context context, String detail) {
        createChannel(context);
        context.getSystemService(NotificationManager.class)
                .notify(WATCHDOG_ID, status(context, detail));
    }

    public static void showCall(
            Context context, String callId, String direction, String state, String number) {
        if (callId == null || callId.isEmpty() || "ended".equals(state) || "unknown".equals(state))
            return;
        boolean incoming = "incoming".equals(direction) && "incoming".equals(state);
        if (incoming) createCallChannel(context);
        else createChannel(context);
        Intent screenIntent =
                new Intent(context, CallScreenActivity.class)
                        .setData(Uri.parse("telesim-call://screen/" + Uri.encode(callId)))
                        .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra(CallScreenActivity.EXTRA_CALL_ID, callId);
        PendingIntent screen =
                PendingIntent.getActivity(
                        context,
                        1,
                        screenIntent,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String displayNumber = number == null ? "" : number.trim();
        String text =
                incoming
                        ? (displayNumber.isEmpty() ? "未知号码 · 可直接接听或拒接" : "可直接在 Android 接听或拒接")
                        : "通话进行中 · 点按查看";
        Notification.Builder builder =
                new Notification.Builder(context, incoming ? CALL_CHANNEL : CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                        .setContentTitle(
                                incoming
                                        ? (displayNumber.isEmpty() ? "TeleSIM 来电" : displayNumber)
                                        : "TeleSIM 通话")
                        .setContentText(text)
                        .setContentIntent(screen)
                        .setCategory(Notification.CATEGORY_CALL)
                        .setSubText(incoming ? "TeleSIM · 来电" : "TeleSIM · 通话")
                        .setVisibility(Notification.VISIBILITY_PUBLIC)
                        .setOngoing(true)
                        .setOnlyAlertOnce(true);
        if (incoming) {
            builder.setPriority(Notification.PRIORITY_HIGH)
                    .setFullScreenIntent(screen, true)
                    .addAction(
                            android.R.drawable.sym_action_call,
                            "接听",
                            CallNotificationActionReceiver.pendingIntent(context, callId, "answer"))
                    .addAction(
                            android.R.drawable.ic_menu_close_clear_cancel,
                            "拒接",
                            CallNotificationActionReceiver.pendingIntent(
                                    context, callId, "reject"));
        } else {
            builder.addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "挂断",
                    CallNotificationActionReceiver.pendingIntent(context, callId, "end"));
        }
        context.getSystemService(NotificationManager.class)
                .notify(callId, CALL_ID, builder.build());
    }

    public static void clearCall(Context context, String callId) {
        context.getSystemService(NotificationManager.class).cancel(callId, CALL_ID);
    }
}
