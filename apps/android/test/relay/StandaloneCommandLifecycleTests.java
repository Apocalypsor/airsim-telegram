package moe.dov.telesim.phonecontrol;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import javax.net.ssl.*;

/** Real command configuration coordinator and socket connector, with no phone/network I/O. */
public final class StandaloneCommandLifecycleTests {
    static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    static void await(CountDownLatch latch) throws Exception {
        check(latch.await(2, TimeUnit.SECONDS), "latch timeout");
    }

    public static void main(String[] args) throws Exception {
        var config = new AtomicReference<String>("A");
        var retry = new RelayCommandRetryState();
        var owner = new RelayCommandConfiguration<String>(config::get, value -> value, retry);
        var old = owner.snapshot();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var pulls = new AtomicInteger();
        var closes = new AtomicInteger();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending =
                    executor.submit(() -> {
                        entered.countDown();
                        await(resume);
                        if (owner.isCurrent(old)) pulls.incrementAndGet();
                        return null;
                    });
            await(entered);
            config.set("B");
            var current = owner.snapshot();
            retry.attach(current.epoch(), () -> closes.incrementAndGet());
            resume.countDown();
            pending.get(2, TimeUnit.SECONDS);
            check(
                    pulls.get() == 0 && closes.get() == 0,
                    "old heartbeat snapshot resurrected or closed new socket");
            check(owner.isCurrent(current), "old consumer changed authoritative scope");
            config.set(null);
            check(
                    !owner.isCurrent(current) && closes.get() == 1,
                    "cloud off failed to cancel pending results");
            owner.stop();
            config.set("C");
            check(owner.snapshot().scope() == null, "stopped owner revived");
        } finally {
            executor.shutdownNow();
        }

        for (String stage : new String[] {"tcp", "tls", "upgrade"}) {
            var socket = new BlockingSocket(stage);
            var state = new RelayCommandRetryState();
            long epoch = state.configure("A");
            var pool = Executors.newSingleThreadExecutor();
            try {
                var future =
                        pool.submit(() -> {
                            try {
                                // The injected socket performs no real I/O; a numeric host also
                                // prevents InetSocketAddress from consulting external DNS here.
                                StandaloneWebSocket.connect(
                                        URI.create("wss://127.0.0.1/connect"),
                                        "test-only",
                                        value -> state.attach(epoch, value),
                                        () -> socket);
                                throw new AssertionError("cancelled attempt succeeded");
                            } catch (IOException expected) {
                            }
                            return null;
                        });
                await(socket.entered);
                state.configure(null);
                future.get(2, TimeUnit.SECONDS);
                check(socket.closed.get(), "pending " + stage + " socket leaked");
                check(socket.connectTimeout == 8000, "TCP timeout missing");
                check(
                        "HTTPS".equals(socket.endpointAlgorithm),
                        "TLS hostname verification disabled");
            } finally {
                pool.shutdownNow();
                socket.close();
            }
        }
        pingsAreAnsweredWhileACommandRuns();
        System.out.println(
                "Standalone command lifecycle tests passed (paused heartbeat, pending"
                        + " TCP/TLS/upgrade)");
    }

    /** Unmasked server frame to the phone. */
    private static byte[] frame(int opcode, String text) {
        byte[] payload = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return java.nio.ByteBuffer.allocate(2 + payload.length)
                .put((byte) (0x80 | opcode))
                .put((byte) payload.length)
                .put(payload)
                .array();
    }

    /** Next masked frame from the phone, as opcode + ":" + text. */
    private static String received(DataInputStream input) throws Exception {
        int opcode = input.readUnsignedByte() & 15;
        byte[] payload = new byte[input.readUnsignedByte() & 127], mask = new byte[4];
        input.readFully(mask);
        input.readFully(payload);
        for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        return opcode + ":" + new String(payload, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void pingsAreAnsweredWhileACommandRuns() throws Exception {
        var toPhone = new PipedOutputStream();
        var phoneInput = new PipedInputStream(toPhone, 65536);
        var phoneOutput = new PipedOutputStream();
        var fromPhone = new DataInputStream(new PipedInputStream(phoneOutput, 65536));
        var ssl = new BlockingSocket("none");
        var constructor =
                StandaloneWebSocket.class.getDeclaredConstructor(
                        SSLSocket.class, BufferedInputStream.class, OutputStream.class);
        constructor.setAccessible(true);
        var socket = constructor.newInstance(ssl, new BufferedInputStream(phoneInput), phoneOutput);
        var lanes = new CommandLanes();
        var finish = new CountDownLatch(1);
        var pool = Executors.newCachedThreadPool();
        try {
            pool.execute(() -> {
                try {
                    while (true) {
                        String command =
                                new String(
                                        socket.read().payload(),
                                        java.nio.charset.StandardCharsets.UTF_8);
                        lanes.run(
                                command.equals("sms"),
                                socket,
                                () -> {
                                    if (command.equals("sms")) finish.await();
                                    return command + " done";
                                });
                    }
                } catch (Exception closed) {
                }
            });
            toPhone.write(frame(1, "sms"));
            toPhone.write(frame(9, "alive?"));
            toPhone.write(frame(1, "end"));
            toPhone.flush();
            var answers = new java.util.HashSet<String>();
            for (int i = 0; i < 2; i++)
                answers.add(pool.submit(() -> received(fromPhone)).get(3, TimeUnit.SECONDS));
            check(
                    answers.equals(java.util.Set.of("10:alive?", "1:end done")),
                    "a slow SMS silenced the socket: " + answers);
            finish.countDown();
            check(
                    "1:sms done"
                            .equals(
                                    pool.submit(() -> received(fromPhone))
                                            .get(3, TimeUnit.SECONDS)),
                    "slow result lost");
            // Pongs and results come from different threads; their frames must never interleave.
            var start = new CountDownLatch(1);
            pool.execute(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 300; i++) socket.writeText("result");
                } catch (Exception e) {
                }
            });
            pool.execute(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 300; i++) {
                        toPhone.write(frame(9, "ping"));
                        toPhone.flush();
                    }
                } catch (Exception e) {
                }
            });
            start.countDown();
            var mixed =
                    pool.submit(
                                    () -> {
                                        for (int i = 0; i < 600; i++) {
                                            String next = received(fromPhone);
                                            if (!next.equals("1:result") && !next.equals("10:ping"))
                                                return next;
                                        }
                                        return "ok";
                                    })
                            .get(10, TimeUnit.SECONDS);
            check("ok".equals(mixed), "interleaved frames");
            // The server is gone when the result is ready: the socket closes, so the phone
            // reconnects.
            fromPhone.close();
            lanes.run(true, socket, () -> "late");
            for (int i = 0; i < 200 && !ssl.closed.get(); i++) Thread.sleep(10);
            check(ssl.closed.get(), "a failed reply must release the socket");
        } finally {
            finish.countDown();
            lanes.stop();
            pool.shutdownNow();
            socket.close();
        }
    }

    static final class BlockingSocket extends SSLSocket {
        final String stage;
        final CountDownLatch entered = new CountDownLatch(1), released = new CountDownLatch(1);
        final AtomicBoolean closed = new AtomicBoolean();
        int connectTimeout;
        String endpointAlgorithm;

        BlockingSocket(String stage) {
            this.stage = stage;
        }

        void block(String at) throws IOException {
            if (!stage.equals(at)) return;
            entered.countDown();
            try {
                released.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("synthetic cancelled connection");
        }

        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            connectTimeout = timeout;
            block("tcp");
        }

        @Override
        public void startHandshake() throws IOException {
            block("tls");
        }

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    block("upgrade");
                    return -1;
                }
            };
        }

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public void close() {
            closed.set(true);
            released.countDown();
        }

        @Override
        public SSLParameters getSSLParameters() {
            return new SSLParameters();
        }

        @Override
        public void setSSLParameters(SSLParameters p) {
            endpointAlgorithm = p.getEndpointIdentificationAlgorithm();
        }

        public String[] getSupportedCipherSuites() {
            return new String[0];
        }

        public String[] getEnabledCipherSuites() {
            return new String[0];
        }

        public void setEnabledCipherSuites(String[] v) {}

        public String[] getSupportedProtocols() {
            return new String[0];
        }

        public String[] getEnabledProtocols() {
            return new String[0];
        }

        public void setEnabledProtocols(String[] v) {}

        public SSLSession getSession() {
            return null;
        }

        public void addHandshakeCompletedListener(HandshakeCompletedListener v) {}

        public void removeHandshakeCompletedListener(HandshakeCompletedListener v) {}

        public void setUseClientMode(boolean v) {}

        public boolean getUseClientMode() {
            return true;
        }

        public void setNeedClientAuth(boolean v) {}

        public boolean getNeedClientAuth() {
            return false;
        }

        public void setWantClientAuth(boolean v) {}

        public boolean getWantClientAuth() {
            return false;
        }

        public void setEnableSessionCreation(boolean v) {}

        public boolean getEnableSessionCreation() {
            return true;
        }
    }
}
