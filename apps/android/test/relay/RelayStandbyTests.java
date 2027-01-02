package moe.dov.telesim.phonecontrol;

import static moe.dov.telesim.phonecontrol.RelayCommandRetryState.Link.*;
import static moe.dov.telesim.phonecontrol.RelayCommandRetryState.health;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/** Replays screen-off, network changes, late callbacks and server limits on a made-up clock. */
public final class RelayStandbyTests {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void main(String[] args) {
        heartbeatsFitTheOnlineWindow();
        failedHeartbeatsBackOff();
        networkCallbacksReportEdgesOnce();
        abandonedConnectionsStayDead();
        onlyDeadConnectionsAreReplaced();
        aServerRestartDoesNotLeaveALongPause();
        System.out.println("RelayStandbyTests passed");
    }

    private static void heartbeatsFitTheOnlineWindow() {
        var beat = new RelayHeartbeatSchedule();
        check(beat.due(1, 0), "a new binding reports at once");
        beat.succeeded(1, 0);
        check(!beat.due(1, 119_999) && beat.due(1, 120_000), "screen on: every 120 s");
        beat.screenOff(true);
        check(
                !beat.due(1, 59_999) && beat.due(1, 60_000),
                "screen off: early enough for a late alarm and a retry");
        beat.succeeded(1, 60_000);
        check(beat.due(1, 400_000), "overdue after a long sleep");
        beat.succeeded(1, 400_000);
        check(!beat.due(1, 400_001), "missed beats are not replayed");

        beat.recover(1, 410_000);
        check(beat.due(1, 410_000), "a restored network is reported at once");
        beat.succeeded(1, 410_100);
        beat.recover(1, 410_200);
        check(
                !beat.due(1, 410_200) && beat.due(1, 415_100),
                "several callbacks at a time cause one heartbeat");

        beat.succeeded(2, 500_000);
        beat.recover(1, 510_000);
        check(!beat.due(2, 510_000), "a late callback for the old binding changes nothing");
        check(beat.deadline(1) == Long.MAX_VALUE, "the old binding never beats again");
    }

    private static void failedHeartbeatsBackOff() {
        var beat = new RelayHeartbeatSchedule();
        beat.failed(1, 0, new IOException("offline"));
        check(!beat.due(1, 29_999) && beat.due(1, 30_000), "no quick retry before any success");
        beat.recover(1, 1_000);
        check(beat.due(1, 1_000), "a new network ends the pause after a network error");

        beat.succeeded(1, 2_000);
        beat.failed(1, 134_000, new IOException("timeout"));
        check(
                !beat.due(1, 135_999) && beat.due(1, 136_000),
                "one quick retry before the server shows the phone offline");
        beat.failed(1, 137_000, new IOException("timeout"));
        check(!beat.due(1, 166_999) && beat.due(1, 167_000), "then the normal pause");

        beat.succeeded(1, 170_000);
        beat.failed(1, 300_000, new RelayHTTPException(429, "", 180_000));
        beat.failed(1, 301_000, new IOException("sent by hand, offline"));
        beat.recover(1, 302_000);
        check(
                !beat.due(1, 479_999) && beat.due(1, 480_000),
                "nothing shortens a pause the server asked for");
        check(beat.due(2, 303_000), "except binding to another server");
    }

    private static void networkCallbacksReportEdgesOnce() {
        var network = new RelayNetworkState<String>();
        check(!network.available("wifi"), "the first network is not a change");
        check(!network.validated("wifi", true), "nor is its first validation");
        check(!network.available("wifi"), "a repeated callback is not a change");
        check(network.available("cell"), "Wi-Fi to mobile");
        network.lost("wifi");
        check(!network.available("cell"), "the late loss of Wi-Fi does not affect mobile");
        network.lost("cell");
        check(network.available("cell"), "the same network after a gap is a new path");

        check(!network.blocked("cell", false), "never blocked");
        check(!network.blocked("cell", true) && network.blocked("cell", false), "unblocked");
        check(!network.validated("cell", true), "first validation");
        check(
                !network.validated("cell", false) && network.validated("cell", true),
                "the internet is back");
        check(!network.validated("cell", true), "reported once");
    }

    private static void abandonedConnectionsStayDead() {
        var retry = new RelayCommandRetryState();
        long epoch = retry.configure("first");
        long old = retry.transport();
        var closed = new AtomicInteger();
        check(retry.attach(epoch, old, closed::incrementAndGet), "connected");
        retry.failedFor(epoch, old, 10, 0, new IOException(), 0);
        retry.abandonTransport(epoch, 11);
        check(closed.get() == 1 && retry.remainingMillis(11) == 0, "closed, next one at once");
        check(
                !retry.attach(epoch, old, closed::incrementAndGet) && closed.get() == 2,
                "a handshake that finishes late is closed");
        check(
                retry.failedFor(epoch, old, 12, 0, new IOException(), 0) == null
                        && retry.remainingMillis(12) == 0,
                "the error of the closed connection causes no pause");

        retry.failedFor(
                epoch, retry.transport(), 20, 0, new RelayHTTPException(429, "", 75_000), 0);
        retry.abandonTransport(epoch, 21);
        retry.serverAnswered(epoch, 22);
        check(retry.remainingMillis(22) == 74_998, "a pause the server asked for still counts");

        long next = retry.configure("second");
        check(retry.attach(next, closed::incrementAndGet), "bound again");
        retry.abandonTransport(epoch, 30);
        check(closed.get() == 2, "a late callback does not close the new binding's connection");
    }

    private static void onlyDeadConnectionsAreReplaced() {
        check(health(false, 1_000, 1_000) == DETACHED, "not connected");
        check(health(true, 50_000, 0) == FRESH, "some pings may be lost");
        check(health(true, 50_001, 0) == STALE, "silence");
        check(health(true, 1_000, 1_001) == FRESH, "a frame that arrives meanwhile");

        var retry = new RelayCommandRetryState();
        long epoch = retry.configure("agent");
        check(!retry.shouldRecover(epoch, 1_000, FRESH, true, false), "healthy when woken up");
        check(!retry.shouldRecover(epoch, 1_000, DETACHED, false, false), "pausing as planned");
        check(retry.shouldRecover(epoch, 1_000, STALE, false, false), "dead");
        check(
                !retry.shouldRecover(epoch, 1_001, DETACHED, true, false),
                "further wake-up signals leave the new handshake alone");
        check(
                retry.shouldRecover(epoch, 1_002, FRESH, false, true),
                "connections do not survive a change of network");
        check(
                retry.shouldRecover(epoch, 10_000, DETACHED, true, false),
                "a woken phone does not wait for the pause to end");
        long replacement = retry.configure("replacement");
        check(
                retry.shouldRecover(replacement, 10_001, DETACHED, true, false),
                "a new binding starts over");
        check(!retry.shouldRecover(epoch, 20_000, STALE, true, true), "the old one is over");
    }

    private static void aServerRestartDoesNotLeaveALongPause() {
        var retry = new RelayCommandRetryState();
        long epoch = retry.configure("agent");
        long now = 0;
        for (int i = 0; i < 4; i++) {
            retry.failedFor(
                    epoch, retry.transport(), now, 0, new RelayHTTPException(502, "proxy"), 0);
            now += retry.remainingMillis(now);
        }
        retry.failedFor(epoch, retry.transport(), now, 0, new RelayHTTPException(502, "proxy"), 0);
        check(retry.remainingMillis(now) == 240_000, "502 backs off to minutes");
        retry.serverAnswered(epoch, now + 1);
        check(retry.remainingMillis(now + 1) == 0, "an accepted heartbeat ends the pause");
        check(
                retry.failedFor(epoch, retry.transport(), now + 2, 0, new IOException(), 0)
                                .delayMillis()
                        > 3_000,
                "but a connection that keeps failing still backs off");
    }
}
