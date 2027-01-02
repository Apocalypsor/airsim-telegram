package moe.dov.telesim.phonecontrol;

/** Refreshes the visible page's live values without rebuilding it. */
final class LiveStatusPoller {
    interface Scheduler {
        void postDelayed(Runnable task, long delayMillis);

        void removeCallbacks(Runnable task);
    }

    private final Runnable refresh;
    private final Scheduler scheduler;
    private final long intervalMillis;
    private boolean running;
    private final Runnable tick =
            new Runnable() {
                @Override
                public void run() {
                    if (!running) return;
                    try {
                        refresh.run();
                    } catch (RuntimeException error) {
                        BridgeLog.error("status_poll_failed", error);
                    } finally {
                        if (running) scheduler.postDelayed(this, intervalMillis);
                    }
                }
            };

    LiveStatusPoller(Runnable refresh, Scheduler scheduler, long intervalMillis) {
        this.refresh = refresh;
        this.scheduler = scheduler;
        this.intervalMillis = intervalMillis;
    }

    void start() {
        if (running) return;
        running = true;
        tick.run();
    }

    void stop() {
        running = false;
        scheduler.removeCallbacks(tick);
    }
}
