package android.os;

public final class Process {
    public static int uid = 2000;

    public static int myUid() {
        return uid;
    }

    // Linux test hosts have a real /proc, so the stale-bridge scan runs there and not on macOS.
    public static int myPid() {
        return (int) ProcessHandle.current().pid();
    }

    public static void killProcess(int pid) {
        throw new AssertionError("tests must not stop a host process");
    }
}
