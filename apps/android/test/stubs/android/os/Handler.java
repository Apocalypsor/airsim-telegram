package android.os;

public final class Handler {
    public Handler(Looper looper) {}

    /** Tests replace it to model a busy main thread. */
    public static java.util.concurrent.Executor runner = Runnable::run;

    // This synchronous test looper has no pending callbacks after post/postDelayed returns.
    public void removeCallbacks(Runnable action) {}

    public boolean post(Runnable action) {
        runner.execute(action);
        return true;
    }

    public boolean postDelayed(Runnable action, long delayMillis) {
        action.run();
        return true;
    }
}
