package moe.dov.telesim.phonecontrol;

import android.app.Application;

public final class StandaloneBridgeApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        SMSCommandExecutor.setSuccessObserver(
                (command, sub, date) -> LocalSMSProvider.agentSent(this, command, sub, date));
        BridgeLog.initialize(this);
        CrashReporter.install(this);
        BridgeLog.info("standalone_application_started sdk=" + android.os.Build.VERSION.SDK_INT);
        ShizukuBridgeManager.initialize(this);
        RootSmsSender.install(this);
        AgentWatchdogReceiver.schedule(this);
        StandaloneAgentService.start(this);
    }
}
