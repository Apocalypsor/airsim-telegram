package com.airsim.phonecontrol;

import org.json.JSONObject;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

public final class TelegramPairingTests {
    public static void main(String[] args) throws Exception {
        serverAddresses();
        codes();
        links();
        answers();
        failures();
        linkStatus();
        System.out.println("TelegramPairingTests passed");
    }

    private static void serverAddresses() {
        String[][] accepted = {
            {"sim.example.com", "https://sim.example.com"},
            {"  https://SIM.Example.com/  ", "https://sim.example.com"},
            {"HTTPS://sim.example.com:443", "https://sim.example.com"},
            {"sim.example.com:8443", "https://sim.example.com:8443"},
            {"https://sim.example.com/app?tab=calls#top", "https://sim.example.com"},
            {"10.0.2.2:8443", "https://10.0.2.2:8443"},
            {"https://[fd00::1]:8443/", "https://[fd00::1]:8443"},
            {"例子.example.com", "https://xn--fsqu00a.example.com"},
        };
        for (String[] item : accepted) equal(item[1], TelegramPairing.server(item[0]));
        equal("请填写服务器地址", rejected("  "));
        equal("请填写服务器地址", rejected(null));
        equal("服务器地址必须以 https:// 开头", rejected("http://sim.example.com"));
        equal("服务器地址必须以 https:// 开头", rejected("ftp://sim.example.com"));
        for (String invalid :
                new String[] {
                    "https://",
                    "https:///pair",
                    "user:pass@sim.example.com",
                    "sim example.com",
                    "sim.example.com:0",
                    "sim.example.com:70000",
                    "sim.example.com:port",
                    "sim_server"
                }) {
            equal("服务器地址不对，例如 sim.example.com", rejected(invalid));
        }
    }

    private static String rejected(String input) {
        try {
            throw new AssertionError("accepted " + input + " as " + TelegramPairing.server(input));
        } catch (IllegalArgumentException expected) {
            return expected.getMessage();
        }
    }

    private static void codes() {
        for (String typed :
                new String[] {
                    "12345678", "1234 5678", " 1234\u00a05678\n", "1234-5678", "１２３４５６７８"
                }) {
            equal("12345678", TelegramPairing.code(typed));
        }
        for (String invalid : new String[] {null, "", "1234567", "123456789", "1234567a"}) {
            equal("", TelegramPairing.code(invalid));
        }
        equal("", TelegramPairing.displayCode(""));
        equal("1234", TelegramPairing.displayCode("1234"));
        equal("1234 5", TelegramPairing.displayCode("12345"));
        equal("1234 5678", TelegramPairing.displayCode("1234 5678"));
        equal("1234 5678", TelegramPairing.displayCode("1234567899"));
    }

    private static void links() {
        equal(
                new TelegramPairing.Link("https://sim.example.com", "12345678"),
                TelegramPairing.link(
                        "airsim-telegram://pair?server=https%3A%2F%2Fsim.example.com&code=12345678"));
        equal(
                new TelegramPairing.Link("https://sim.example.com:8443", "12345678"),
                TelegramPairing.link(
                        "airsim-telegram://pair?code=1234%205678&server=https://sim.example.com:8443/&x=1"));
        for (String invalid :
                new String[] {
                    "airsim-telegram://pair?server=http%3A%2F%2Fsim.example.com&code=12345678",
                    "airsim-telegram://pair?server=sim.example.com&code=12345678",
                    "airsim-telegram://pair?server=https://user@sim.example.com&code=12345678",
                    "airsim-telegram://pair?server=https://sim.example.com",
                    "airsim-telegram://pair?server=https://sim.example.com&code=1234",
                    "airsim-telegram://pair?code=12345678",
                    "airsim-telegram://pair",
                    "airsim-telegram://other?server=https://sim.example.com&code=12345678",
                    "https://pair?server=https://sim.example.com&code=12345678",
                    "airsim-telegram://pair?server=%ZZ&code=12345678",
                    "not a uri"
                }) {
            if (TelegramPairing.link(invalid) != null)
                throw new AssertionError("accepted " + invalid);
        }
    }

    private static void answers() throws Exception {
        String server = "https://sim.example.com";
        var bound =
                TelegramPairing.answer(
                        server,
                        200,
                        new JSONObject()
                                .put("device_id", "phone-1")
                                .put("device_secret", "s".repeat(32))
                                .put("bot_username", "@my_sim_bot")
                                .toString());
        equal(true, bound.bound());
        equal("已绑定 @my_sim_bot", bound.message());
        equal(server, bound.registration().getString("relay_url"));
        equal("phone-1", bound.registration().getString("device_id"));
        equal("s".repeat(32), bound.registration().getString("device_secret"));
        equal("my_sim_bot", bound.registration().getString("bot_username"));

        refused(404, "{\"error\":\"invalid_code\"}", "配对码不对或已过期，请在 Telegram 重新获取");
        refused(429, "{\"error\":\"too_many_attempts\"}", "尝试次数过多，请稍后再试");
        refused(503, "<html>", "服务器暂时出错（HTTP 503），请稍后再试");
        // Another web server, a redirect, or a reply without credentials must not look like a wrong
        // code.
        String other = "这个地址不是 AirSIM Telegram 服务器，请检查服务器地址";
        refused(404, "<html>Not found</html>", other);
        refused(301, "", other);
        refused(200, "<html>Welcome</html>", other);
        refused(200, "{\"device_id\":\"phone-1\"}", other);
    }

    private static void refused(int status, String body, String message) throws Exception {
        var outcome = TelegramPairing.answer("https://sim.example.com", status, body);
        equal(false, outcome.bound());
        equal(message, outcome.message());
    }

    private static void failures() {
        String unreachable = "连不上服务器，请检查服务器地址和手机网络";
        equal(unreachable, TelegramPairing.failure(new UnknownHostException("sim.example.com")));
        equal(unreachable, TelegramPairing.failure(new ConnectException("refused")));
        equal(unreachable, TelegramPairing.failure(new SocketTimeoutException()));
        String certificate = "服务器证书不受信任，请检查域名和证书是否有效";
        var handshake = new SSLHandshakeException("handshake");
        handshake.initCause(new CertificateException("Trust anchor not found"));
        equal(certificate, TelegramPairing.failure(handshake));
        equal(
                certificate,
                TelegramPairing.failure(new SSLPeerUnverifiedException("Hostname not verified")));
        equal(
                "无法建立 HTTPS 连接，请检查服务器是否启用了 HTTPS",
                TelegramPairing.failure(new SSLException("Unable to parse TLS packet header")));
        equal("服务器暂时出错（HTTP 502）", TelegramPairing.failure(new RelayHTTPException(502, "")));
        equal("服务器要求稍后再连", TelegramPairing.failure(new RelayHTTPException(429, "")));
        equal("和服务器的连接中断", TelegramPairing.failure(new java.io.EOFException()));
    }

    private static void linkStatus() throws Exception {
        var registration =
                new JSONObject()
                        .put("relay_url", "https://sim.example.com:8443")
                        .put("bot_username", "my_sim_bot");
        status("UNBOUND 未绑定", TelegramLinkStatus.of(null, false, false, ""));
        status("CONNECTING 正在连接", TelegramLinkStatus.of(registration, false, false, ""));
        status("CONNECTED 已连接 @my_sim_bot", TelegramLinkStatus.of(registration, false, true, ""));
        equal(
                "sim.example.com:8443",
                TelegramLinkStatus.of(registration, false, true, "").detail());
        var down = TelegramLinkStatus.of(registration, false, false, "和服务器的连接中断");
        status("DISCONNECTED 已断开", down);
        equal("和服务器的连接中断。会自动重试", down.detail());
        // An unbound phone must be told to bind again, never that it will reconnect by itself.
        equal(
                TelegramLinkStatus.REVOKED,
                TelegramLinkStatus.of(registration, true, false, "服务器拒绝了连接（HTTP 401）").detail());
    }

    private static void status(String expected, TelegramLinkStatus status) {
        equal(expected, status.phase() + " " + status.title());
    }

    private static void equal(Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("expected=" + expected + " actual=" + actual);
        }
    }
}
