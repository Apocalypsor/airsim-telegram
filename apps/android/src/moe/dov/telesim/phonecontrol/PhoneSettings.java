package moe.dov.telesim.phonecontrol;

import static moe.dov.telesim.phonecontrol.LocalPhoneUI.*;
import static moe.dov.telesim.phonecontrol.PhoneComponents.*;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/** The settings index. A group's form is only built when it is opened. */
final class PhoneSettings {
    enum Group {
        ACCOUNT("默认通话卡"),
        SIM("SIM 卡名称和号码"),
        ROLES("默认应用"),
        SMS("短信接收"),
        BACKGROUND("后台运行"),
        BRIDGE("音频桥"),
        AUDIO("音频兼容性"),
        DIAGNOSTICS("服务诊断"),
        ABOUT("关于");

        final String title;

        Group(String title) {
            this.title = title;
        }
    }

    record State(
            boolean dialer, boolean smsApp, boolean inbox, boolean background, String account) {}

    final LinearLayout body;
    private final Consumer<Group> open;
    private final TextView telegram, bridge;

    PhoneSettings(Context c, State state, Consumer<Group> open, Runnable showBinding) {
        this.open = open;
        body = page(c, 16);
        body.addView(header(c, "设置", null));
        LinearLayout binding = row(c);
        binding.setBackground(ripple(c, surface(c), 14));
        binding.setMinimumHeight(dp(c, 72));
        binding.setPaddingRelative(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        binding.setFocusable(true);
        binding.setOnClickListener(v -> showBinding.run());
        TextView image = text(c, "", 14, accent(c));
        image.setCompoundDrawablesRelative(icon(c, "send", accent(c), 22), null, null, null);
        binding.addView(image, dp(c, 38), -2);
        LinearLayout copy = column(c);
        TextView name = text(c, "Telegram 机器人", 17, textColor(c));
        medium(name);
        copy.addView(name);
        telegram = text(c, "", 13, muted(c));
        copy.addView(telegram, top(c, 3));
        binding.addView(copy, flex());
        TextView arrow = text(c, "", 14, accent(c));
        arrow.setCompoundDrawablesRelative(null, null, icon(c, "next", accent(c), 18), null);
        binding.addView(arrow);
        body.addView(binding, top(c, 4));

        section(body, "电话与短信");
        group("sim", Group.ACCOUNT, state.account());
        divider(body);
        group("edit", Group.SIM, "");
        divider(body);
        group(
                "apps",
                Group.ROLES,
                state.dialer() && state.smsApp()
                        ? "电话、短信"
                        : state.dialer() ? "电话" : state.smsApp() ? "短信" : "未设置");
        divider(body);
        group("sms", Group.SMS, state.inbox() ? "已授权读取" : "仅广播");

        section(body, "音频与权限");
        bridge = group("audio", Group.BRIDGE, "");
        divider(body);
        String policy = "auto".equals(AppConfig.callAudioVolumeSelection(c)) ? "自动" : "自定义";
        group("hearing", Group.AUDIO, policy);
        divider(body);
        TextView background = group("bolt", Group.BACKGROUND, state.background() ? "已允许" : "未允许");
        if (!state.background()) background.setTextColor(warning(c));

        section(body, "更多");
        group("debug", Group.DIAGNOSTICS, "连接与日志");
        divider(body);
        group("info", Group.ABOUT, AppInformation.version(c));
    }

    void bind(TelegramLinkStatus link, String privilege) {
        update(telegram, link.title());
        update(bridge, privilege.isEmpty() ? "待连接" : privilege);
    }

    private TextView group(String icon, Group group, String value) {
        return entry(body, icon, group.title, value, () -> open.accept(group));
    }

    private static void update(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }
}
