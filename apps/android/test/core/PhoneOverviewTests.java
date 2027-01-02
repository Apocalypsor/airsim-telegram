package moe.dov.telesim.phonecontrol;

import moe.dov.telesim.phonecontrol.CallDiagnosticFlow.Node;
import moe.dov.telesim.phonecontrol.CallDiagnosticFlow.Snapshot;
import moe.dov.telesim.phonecontrol.CallDiagnosticFlow.State;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class PhoneOverviewTests {
    private static void check(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }

    private static Snapshot call(long seq, boolean ended, State rx, State tx) {
        return call(seq, ended, rx, tx, CallDiagnosticFlow.TELEGRAM);
    }

    private static Snapshot call(long seq, boolean ended, State rx, State tx, String transport) {
        List<Node> nodes = new ArrayList<>();
        for (int i = 1; i <= 9; i++) {
            State state = i == 7 ? rx : i == 8 ? tx : State.OK;
            nodes.add(new Node("N" + i, "node" + i, state, "evidence" + i, "", 2000));
        }
        return new Snapshot(
                seq, "呼出", ended ? "ended" : "active", ended, 136000, transport, seq, nodes);
    }

    public static void main(String[] args) throws Exception {
        var good = call(1, true, State.OK, State.OK);
        var bad = call(2, true, State.ERROR, State.SKIPPED);
        var live = call(3, false, State.OK, State.RUNNING);
        check(CallFlowPresentation.latest(List.of()) == null, "empty is not a sample call");
        check(
                CallFlowPresentation.latest(List.of(bad, good)) == bad,
                "latest by completion, not display order");
        check(CallFlowPresentation.latest(List.of(bad, good, live)) == live, "prefer active call");
        check(
                CallFlowPresentation.summary(null).state() == State.WAITING,
                "no false success at startup");
        check(CallFlowPresentation.summary(good).title().equals("9 项检测通过"), "all nine passed");
        check(
                CallFlowPresentation.summary(live).state() == State.RUNNING,
                "live result stays provisional");
        check(
                CallFlowPresentation.summary(bad).title().equals("N7 上行接收异常"),
                "identify direction and point");
        check(
                CallFlowPresentation.relatedFailure(bad, bad.nodes().get(7)) == bad.nodes().get(6),
                "N8 skip links to N7 from the same call");
        check(
                CallFlowPresentation.relatedFailure(good, good.nodes().get(7)) == null,
                "no invented N7 issue");
        var warning = call(4, true, State.ERROR, State.WARNING);
        check(
                CallFlowPresentation.relatedFailure(warning, warning.nodes().get(7))
                        == warning.nodes().get(6),
                "a blocked N8 may have recorded a warning, preserve that evidence and offer N7");
        check(
                CallFlowPresentation.relatedFailure(bad, bad.nodes().get(4)) == null,
                "do not blame N7 for downlink");
        check(
                CallFlowPresentation.summary(call(4, true, State.WARNING, State.ERROR))
                        .title()
                        .startsWith("N8"),
                "error outranks earlier warning");
        check(
                CallFlowPresentation.summary(call(5, true, State.WARNING, State.OK)).state()
                        == State.WARNING,
                "warning");
        check(
                CallFlowPresentation.summary(call(6, true, State.OK, State.SKIPPED)).state()
                        == State.SKIPPED,
                "skip");
        check(
                CallFlowPresentation.summary(call(7, true, State.OK, State.WAITING)).state()
                        == State.WAITING,
                "pending stays unknown after end");
        check(CallFlowPresentation.duration(136999).equals("02:16"), "timestamp");
        check(CallFlowPresentation.duration(6000000).equals("100:00"), "long call");
        check(CallFlowPresentation.duration(-1).equals("00:00"), "clock reset");

        check(CallFlowPresentation.remote(live), "a call that Telegram is on");
        check(!CallFlowPresentation.remote(good), "an ended call is not in progress");
        check(!CallFlowPresentation.remote(null), "no call");
        check(
                !CallFlowPresentation.remote(
                        call(
                                8,
                                false,
                                State.WAITING,
                                State.WAITING,
                                CallDiagnosticFlow.NO_REMOTE_MEDIA)),
                "someone talking on the phone itself is not a Telegram call");

        var registration = new JSONObject().put("relay_url", "https://sim.example.com");
        check(
                TelegramLinkStatus.of(registration, true, false, "").revoked(),
                "a revoked binding asks to bind again");
        check(
                !TelegramLinkStatus.of(registration, false, false, "网络不可用").revoked(),
                "a dropped connection recovers without binding again");
        System.out.println("Phone overview checks passed");
    }
}
