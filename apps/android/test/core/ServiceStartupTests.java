package moe.dov.telesim.phonecontrol;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public final class ServiceStartupTests {
    private static int checks;

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        ServiceStartGate gate = new ServiceStartGate();
        AtomicInteger launches = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(16), go = new CountDownLatch(1);
        Thread[] threads = new Thread[16];
        for (int i = 0; i < threads.length; i++) {
            threads[i] =
                    new Thread(() -> {
                        ready.countDown();
                        try {
                            go.await();
                        } catch (InterruptedException e) {
                            throw new AssertionError(e);
                        }
                        gate.request(() -> {
                            launches.incrementAndGet();
                            return true;
                        });
                    });
            threads[i].start();
        }
        ready.await();
        go.countDown();
        for (Thread thread : threads) thread.join();
        check(launches.get() == 1, "concurrent requests must issue one OS start");
        check(
                gate.request(() -> true) == ServiceStartGate.Result.PENDING,
                "await lifecycle acknowledgement");
        Object first = new Object(), second = new Object();
        gate.created(first);
        check(
                gate.request(() -> {
                    throw new AssertionError("must not relaunch");
                })
                        == ServiceStartGate.Result.RUNNING,
                "running service is distinct from pending request");
        gate.destroyed(new Object());
        check(
                gate.request(() -> false) == ServiceStartGate.Result.RUNNING,
                "unrelated destruction cannot clear owner");
        gate.destroyed(first);
        check(
                gate.request(() -> false) == ServiceStartGate.Result.REJECTED,
                "null OS result resets pending");
        try {
            gate.request(() -> {
                throw new SecurityException("background denied");
            });
            throw new AssertionError();
        } catch (SecurityException expected) {
        }
        check(
                gate.request(() -> true) == ServiceStartGate.Result.REQUESTED,
                "retry after platform denial");
        gate.created(second);
        gate.destroyed(first);
        check(
                gate.request(() -> false) == ServiceStartGate.Result.RUNNING,
                "late old destruction preserves new service");
        gate.destroyed(second);
        check(
                gate.request(() -> true) == ServiceStartGate.Result.REQUESTED,
                "restart after destruction");
        System.out.println("PASS ServiceStartupTests checks=" + checks);
    }
}
