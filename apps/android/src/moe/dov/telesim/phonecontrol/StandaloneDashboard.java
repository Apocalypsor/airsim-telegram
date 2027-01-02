package moe.dov.telesim.phonecontrol;

import static moe.dov.telesim.phonecontrol.LocalPhoneUI.*;
import static moe.dov.telesim.phonecontrol.PhoneComponents.*;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/** The status page: one compact overview, updated in place while visible. */
final class StandaloneDashboard {
    enum Link {
        BIND,
        TELEGRAM,
        CALL,
        SMS,
        AUDIO,
        PRIVILEGE,
        FLOW,
        BACKGROUND,
        LOGS
    }

    record State(
            TelegramLinkStatus telegram,
            CloudSMSStatus.Summary uploads,
            String privilege,
            boolean bridge,
            boolean background,
            boolean dialer,
            boolean canCall,
            boolean canReceive,
            boolean canSend,
            CallDiagnosticFlow.Snapshot call) {}

    private final Context context;
    private final Consumer<Link> open;
    final LinearLayout body;
    private final TextView heading, detail, bind;
    private final TextView calls, messages, uploads, bridge, privilege, flow, background;
    private final ImageView route;
    private TelegramLinkStatus telegram;
    private Boolean inCall;

    StandaloneDashboard(Context c, String recent, Consumer<Link> open) {
        context = c;
        this.open = open;
        body = page(c, 16);
        body.addView(header(c, "TeleSIM", null));
        heading = text(c, "", 25, textColor(c));
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setAccessibilityHeading(true);
        heading.setCompoundDrawablePadding(dp(c, 8));
        LinearLayout.LayoutParams headline = new LinearLayout.LayoutParams(-2, -2);
        headline.topMargin = dp(c, 4);
        body.addView(heading, headline);
        detail = text(c, "", 14, muted(c));
        body.addView(detail, top(c, 4));

        LinearLayout path = row(c);
        path.setMinimumHeight(dp(c, 48));
        path.setPaddingRelative(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        GradientDrawable base = shape(c, raised(c), 14);
        base.setStroke(dp(c, 1), line(c));
        path.setBackground(base);
        path.setForeground(ripple(c, 0, 14));
        path.setFocusable(true);
        path.setOnClickListener(v ->
                open.accept(
                        telegram.phase() == TelegramLinkStatus.Phase.UNBOUND
                                ? Link.BIND
                                : Link.TELEGRAM));
        String device = AndroidAgentIdentity.deviceName();
        TextView phone = text(c, device.isBlank() ? "安卓" : device, 13, textColor(c));
        phone.setCompoundDrawablesRelative(icon(c, "android", textColor(c), 18), null, null, null);
        phone.setCompoundDrawablePadding(dp(c, 6));
        phone.setMaxLines(2);
        phone.setEllipsize(TextUtils.TruncateAt.END);
        path.addView(phone, new LinearLayout.LayoutParams(0, -2, 2));
        path.addView(rule(), connector());
        route = new ImageView(c);
        route.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        path.addView(route, dp(c, 18), dp(c, 18));
        path.addView(rule(), connector());
        TextView bot = text(c, "Telegram", 13, textColor(c));
        bot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        bot.setCompoundDrawablesRelative(null, null, icon(c, "send", textColor(c), 18), null);
        bot.setCompoundDrawablePadding(dp(c, 6));
        path.addView(bot);
        body.addView(path, top(c, 11));
        bind = button(c, "", true);
        bind.setOnClickListener(v -> open.accept(Link.BIND));
        body.addView(bind, top(c, 12));

        section(body, "服务状态");
        calls = field("call", "通话", Link.CALL);
        divider(body);
        messages = field("sms", "短信", Link.SMS);
        uploads = text(c, "", 13, muted(c));
        uploads.setPaddingRelative(dp(c, 35), 0, dp(c, 8), dp(c, 8));
        body.addView(uploads);
        divider(body);
        bridge = field("audio", "音频桥", Link.AUDIO);
        divider(body);
        privilege = field("privilege", "权限通道", Link.PRIVILEGE);
        divider(body);
        flow = field("debug", "通话诊断", Link.FLOW);
        section(body, "本机服务");
        background = field("bolt", "后台运行", Link.BACKGROUND);
        divider(body);
        TextView activity = entry(body, "history", "最近活动", recent, () -> open.accept(Link.LOGS));
        activity.setMaxLines(2);
        activity.setEllipsize(TextUtils.TruncateAt.END);
    }

    void bind(State s) {
        Context c = context;
        int normal = muted(c);
        int good = success(c);
        int attention = warning(c);
        bindTelegram(s.telegram(), CallFlowPresentation.remote(s.call()));
        value(
                calls,
                !s.dialer() ? "设置默认电话" : s.canCall() ? "可用" : "缺少权限",
                s.dialer() && s.canCall() ? good : attention);
        value(
                messages,
                s.canSend() && s.canReceive()
                        ? "收发已授权"
                        : s.canReceive() ? "仅接收" : s.canSend() ? "仅发送" : "待授权",
                s.canSend() && s.canReceive() ? good : attention);
        boolean uploaded = s.uploads().result() != CloudSMSStatus.Result.NONE;
        uploads.setVisibility(uploaded ? View.VISIBLE : View.GONE);
        if (uploaded)
            value(
                    uploads,
                    s.uploads().description(),
                    s.uploads().retrying() > 0
                                    || s.uploads().result() == CloudSMSStatus.Result.REJECTED
                            ? attention
                            : normal);
        value(bridge, s.bridge() ? "运行中" : "待启动", s.bridge() ? good : attention);
        value(
                privilege,
                s.privilege().isEmpty() ? "待连接" : s.privilege() + " 已连接",
                s.privilege().isEmpty() ? attention : good);
        CallFlowPresentation.Result result = CallFlowPresentation.summary(s.call());
        value(
                flow,
                result.compact(),
                switch (result.state()) {
                    case ERROR -> error(c);
                    case WARNING -> attention;
                    default -> normal;
                });
        value(background, s.background() ? "已允许" : "未允许", s.background() ? good : attention);
    }

    private void bindTelegram(TelegramLinkStatus next, boolean calling) {
        if (next.equals(telegram) && inCall == calling) return;
        telegram = next;
        inCall = calling;
        Context c = context;
        int color =
                switch (next.phase()) {
                    case CONNECTED -> success(c);
                    case CONNECTING -> muted(c);
                    case UNBOUND, DISCONNECTED -> warning(c);
                };
        String symbol =
                calling
                        ? "call"
                        : switch (next.phase()) {
                            case CONNECTED -> "ok";
                            case CONNECTING -> "schedule";
                            case UNBOUND, DISCONNECTED -> "warning";
                        };
        heading.setText(calling ? "通话中" : next.title());
        detail.setText(calling ? next.title() : next.detail());
        route.setImageDrawable(icon(c, symbol, color, 18));
        boolean unbound = next.phase() == TelegramLinkStatus.Phase.UNBOUND;
        bind.setText(unbound ? "绑定 Telegram 机器人" : "重新绑定");
        bind.setVisibility(unbound || next.revoked() ? View.VISIBLE : View.GONE);
    }

    private View rule() {
        View view = new View(context);
        view.setBackgroundColor(outline(context));
        return view;
    }

    private LinearLayout.LayoutParams connector() {
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(0, Math.max(1, dp(context, 1)), .4f);
        params.setMarginStart(dp(context, 6));
        params.setMarginEnd(dp(context, 6));
        return params;
    }

    private TextView field(String icon, String name, Link link) {
        return entry(body, icon, name, "", () -> open.accept(link));
    }

    /** Only touches what changed: the same text again is announced to accessibility tools. */
    private static void value(TextView field, String value, int color) {
        if (!value.contentEquals(field.getText())) field.setText(value);
        if (field.getCurrentTextColor() != color) field.setTextColor(color);
    }
}
