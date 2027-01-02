package moe.dov.telesim.phonecontrol;

import org.json.JSONObject;

import java.net.URI;

/** What the status page says about the link to the Telegram bot. */
record TelegramLinkStatus(Phase phase, String title, String detail) {
    enum Phase {
        UNBOUND,
        CONNECTING,
        CONNECTED,
        DISCONNECTED
    }

    static final String REVOKED = "已在 Telegram 端解除绑定，请重新绑定";

    /**
     * @param revoked the server refused the stored credentials even when they were registered again
     * @param failure why the command channel is down, or "" while the first attempt is still
     *     running
     */
    static TelegramLinkStatus of(
            JSONObject registration, boolean revoked, boolean connected, String failure) {
        if (registration == null) {
            return new TelegramLinkStatus(Phase.UNBOUND, "未绑定", "绑定后在 Telegram 里接打电话、收发短信");
        }
        if (revoked) return new TelegramLinkStatus(Phase.DISCONNECTED, "已断开", REVOKED);
        if (connected) {
            String bot = registration.optString("bot_username");
            return new TelegramLinkStatus(
                    Phase.CONNECTED, bot.isEmpty() ? "已连接" : "已连接 @" + bot, host(registration));
        }
        return failure.isEmpty()
                ? new TelegramLinkStatus(Phase.CONNECTING, "正在连接", host(registration))
                : new TelegramLinkStatus(Phase.DISCONNECTED, "已断开", failure + "。会自动重试");
    }

    /** Only binding again helps; every other interruption ends by itself. */
    boolean revoked() {
        return detail.equals(REVOKED);
    }

    static String host(JSONObject registration) {
        return URI.create(registration.optString("relay_url")).getRawAuthority();
    }
}
