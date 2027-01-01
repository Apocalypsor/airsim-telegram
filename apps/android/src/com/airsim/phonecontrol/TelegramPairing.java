package com.airsim.phonecontrol;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.Locale;

/**
 * Bind-form rules that need no Android: address and code clean-up, pairing links, and POST /v1/pair
 * answers.
 */
final class TelegramPairing {
    static final int CODE_LENGTH = 8;
    static final String LINK_SCHEME = "airsim-telegram";
    static final String LINK_HOST = "pair";

    private static final String NOT_OUR_SERVER = "这个地址不是 AirSIM Telegram 服务器，请检查服务器地址";

    record Link(String server, String code) {}

    /** {@code registration} is null unless the server accepted the code. */
    record Outcome(JSONObject registration, String message) {
        boolean bound() {
            return registration != null;
        }
    }

    private TelegramPairing() {}

    /**
     * The https origin of what the user typed; a bare host becomes https. Paths are dropped because
     * the agent only talks to the root of a server. The exception message is shown to the user.
     */
    static String server(String input) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("请填写服务器地址");
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            if (!"https".equalsIgnoreCase(value.substring(0, scheme))) {
                throw new IllegalArgumentException("服务器地址必须以 https:// 开头");
            }
            value = value.substring(scheme + 3);
        }
        String authority = value.split("[/?#]", 2)[0];
        try {
            int colon = authority.lastIndexOf(':');
            boolean hasPort = colon > authority.lastIndexOf(']');
            String host = hasPort ? authority.substring(0, colon) : authority;
            int port = hasPort ? Integer.parseInt(authority.substring(colon + 1)) : 443;
            if (!host.startsWith("[")) host = IDN.toASCII(host);
            if (port < 1 || port > 65_535) throw new IllegalArgumentException("port");
            URI origin =
                    new URI(
                            "https://"
                                    + host.toLowerCase(Locale.ROOT)
                                    + (port == 443 ? "" : ":" + port));
            if (origin.getHost() == null || origin.getRawUserInfo() != null)
                throw new IllegalArgumentException("host");
            return origin.toString();
        } catch (URISyntaxException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("服务器地址不对，例如 sim.example.com");
        }
    }

    /** The eight digits of a typed or pasted code, or "" when it is not a pairing code. */
    static String code(String input) {
        if (input == null) return "";
        StringBuilder digits = new StringBuilder(CODE_LENGTH);
        for (int index = 0; index < input.length(); index++) {
            char value = input.charAt(index);
            if (Character.isWhitespace(value) || Character.isSpaceChar(value) || value == '-')
                continue;
            int digit = Character.digit(value, 10);
            if (digit < 0) return "";
            digits.append(digit);
        }
        return digits.length() == CODE_LENGTH ? digits.toString() : "";
    }

    /** What the code field shows while typing: at most eight digits as {@code 1234 5678}. */
    static String displayCode(CharSequence typed) {
        StringBuilder shown = new StringBuilder(CODE_LENGTH + 1);
        int digits = 0;
        for (int index = 0; index < typed.length() && digits < CODE_LENGTH; index++) {
            int digit = Character.digit(typed.charAt(index), 10);
            if (digit < 0) continue;
            if (digits == CODE_LENGTH / 2) shown.append(' ');
            shown.append(digit);
            digits++;
        }
        return shown.toString();
    }

    /**
     * {@code airsim-telegram://pair?server=https://…&code=…}, or null when any part is missing or
     * not https.
     */
    static Link link(String uri) {
        try {
            URI parsed = new URI(uri);
            if (!LINK_SCHEME.equals(parsed.getScheme())
                    || !LINK_HOST.equals(parsed.getHost())
                    || parsed.getRawQuery() == null) return null;
            String server = "";
            String code = "";
            for (String pair : parsed.getRawQuery().split("&")) {
                int equals = pair.indexOf('=');
                if (equals < 0) continue;
                // The Charset overload needs API 33.
                String value = URLDecoder.decode(pair.substring(equals + 1), "UTF-8");
                switch (pair.substring(0, equals)) {
                    case "server" -> server = value;
                    case "code" -> code = code(value);
                    default -> {}
                }
            }
            if (code.isEmpty() || !server.toLowerCase(Locale.ROOT).startsWith("https://"))
                return null;
            return new Link(server(server), code);
        } catch (URISyntaxException
                | java.io.UnsupportedEncodingException
                | IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Maps the HTTP answer of POST /v1/pair to a stored registration or a message for the user. */
    static Outcome answer(String server, int status, String body) throws JSONException {
        JSONObject reply;
        try {
            reply = new JSONObject(body);
        } catch (JSONException notJSON) {
            reply = new JSONObject();
        }
        if (status == 200) {
            String device = reply.optString("device_id").trim();
            String secret = reply.optString("device_secret");
            String bot = botName(reply.optString("bot_username"));
            if (device.isEmpty() || secret.isEmpty()) return new Outcome(null, NOT_OUR_SERVER);
            return new Outcome(
                    new JSONObject()
                            .put("device_id", device)
                            .put("device_secret", secret)
                            .put("relay_url", server)
                            .put("bot_username", bot),
                    boundMessage(bot));
        }
        if (status == 404 && "invalid_code".equals(reply.optString("error"))) {
            return new Outcome(null, "配对码不对或已过期，请在 Telegram 重新获取");
        }
        if (status == 429) return new Outcome(null, "尝试次数过多，请稍后再试");
        if (status >= 500) return new Outcome(null, "服务器暂时出错（HTTP " + status + "），请稍后再试");
        return new Outcome(null, NOT_OUR_SERVER);
    }

    static String boundMessage(String bot) {
        return bot.isEmpty() ? "已绑定" : "已绑定 @" + bot;
    }

    /**
     * Telegram user names are ASCII letters, digits and underscores; anything else is not shown.
     */
    static String botName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.startsWith("@")) name = name.substring(1);
        return name.matches("[A-Za-z0-9_]{1,64}") ? name : "";
    }

    /** Why talking to the server failed, in words a user can act on. */
    static String failure(Throwable error) {
        boolean tls = false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RelayHTTPException http) {
                if (http.statusCode() == 429) return "服务器要求稍后再连";
                return http.statusCode() >= 500
                        ? "服务器暂时出错（HTTP " + http.statusCode() + "）"
                        : "服务器拒绝了连接（HTTP " + http.statusCode() + "）";
            }
            if (cause instanceof java.security.cert.CertificateException
                    || cause instanceof java.security.cert.CertPathValidatorException
                    || cause instanceof javax.net.ssl.SSLPeerUnverifiedException) {
                return "服务器证书不受信任，请检查域名和证书是否有效";
            }
            if (cause instanceof javax.net.ssl.SSLException) tls = true;
            if (cause instanceof java.net.UnknownHostException
                    || cause instanceof java.net.ConnectException
                    || cause instanceof java.net.NoRouteToHostException
                    || cause instanceof java.net.SocketTimeoutException) {
                return "连不上服务器，请检查服务器地址和手机网络";
            }
        }
        return tls ? "无法建立 HTTPS 连接，请检查服务器是否启用了 HTTPS" : "和服务器的连接中断";
    }
}
