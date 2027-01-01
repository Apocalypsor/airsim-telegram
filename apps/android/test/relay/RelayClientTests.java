package moe.dov.telesim.phonecontrol;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;

/** The real HTTP client on a counting connection; no socket is opened. */
public final class RelayClientTests {
    private static int sends;
    private static int status = 200;
    private static Runnable beforeAnswer = () -> {};
    private static Connection latest;

    private static final class Connection extends HttpURLConnection {
        boolean closed;

        Connection(URL url) {
            super(url);
            latest = this;
        }

        public void connect() {}

        public void disconnect() {
            closed = true;
        }

        public boolean usingProxy() {
            return false;
        }

        public OutputStream getOutputStream() {
            sends++;
            return new ByteArrayOutputStream();
        }

        public int getResponseCode() {
            beforeAnswer.run();
            return status;
        }

        public InputStream getInputStream() {
            return new ByteArrayInputStream("{\"ok\":true}".getBytes());
        }

        public InputStream getErrorStream() {
            return new ByteArrayInputStream("{\"error\":\"unauthorized\"}".getBytes());
        }
    }

    private interface Call {
        void run() throws Exception;
    }

    private static void fails(Class<? extends Exception> type, Call call, String label)
            throws Exception {
        try {
            call.run();
        } catch (Exception error) {
            check(type.isInstance(error), label + ": " + error);
            return;
        }
        throw new AssertionError(label);
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol ->
                "https".equals(protocol)
                        ? new URLStreamHandler() {
                            protected URLConnection openConnection(URL url) {
                                return new Connection(url);
                            }
                        }
                        : null);
        var client = new StandaloneRelayClient();
        var server = new JSONObject().put("relay_url", "https://server.invalid");

        check(
                client.postJSON(server, "/v1/test", new JSONObject(), 100).getBoolean("ok"),
                "answer is returned");
        check(sends == 1 && latest.closed, "one request, closed afterwards");
        check(
                !latest.getInstanceFollowRedirects(),
                "a redirect must not carry credentials elsewhere");

        for (String unsafe :
                new String[] {"http://server.invalid", "https://user:fixture@server.invalid"}) {
            fails(
                    IllegalArgumentException.class,
                    () ->
                            client.post(
                                    new JSONObject().put("relay_url", unsafe),
                                    "/v1/test",
                                    new JSONObject(),
                                    100),
                    "unsafe address accepted");
        }
        check(sends == 1, "unsafe address was contacted");

        status = 401;
        check(
                client.post(server, "/v1/test", new JSONObject(), 100).status() == 401,
                "post reports the status");
        fails(
                RelayHTTPException.class,
                () -> client.postJSON(server, "/v1/test", new JSONObject(), 100),
                "401 hidden");
        status = 200;

        var binding = new RelayCommandRetryState();
        long old = binding.configure("first binding");
        long current = binding.configure("second binding");
        int before = sends;
        fails(
                IOException.class,
                () -> client.post(server, "/v1/events/sms", new JSONObject(), 100, binding, old),
                "an SMS of a previous binding was sent");
        check(sends == before, "nothing may leave the phone");
        beforeAnswer = () -> binding.configure(null);
        fails(
                IOException.class,
                () ->
                        client.post(
                                server, "/v1/events/sms", new JSONObject(), 100, binding, current),
                "unbinding during the request must discard its answer");
        check(latest.closed, "unbinding closes the request");
        System.out.println("RelayClientTests passed");
    }
}
