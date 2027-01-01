package moe.dov.telesim.phonecontrol;

import android.telecom.Call;

/** Which live call an action or an audio stream may touch. */
public final class CallRepositoryTests {
    private static final String UUID = "d9b59660-05bb-4ea8-9aeb-4505b35c93f9";

    public static void main(String[] args) {
        answerNeverTargetsAnActiveCallWithoutRinging();
        repeatedAnswerPreservesActiveAndHeldCalls();
        rejectTargetsOnlyItsAuthenticatedCall();
        eventsDriveOnlyTheirOwnCall();
        audioNeverLeaksAnotherCall();
        earlyMediaNeedsTheOnlyUnansweredOutgoingCall();
        System.out.println("CallRepositoryTests passed");
    }

    private static void answerNeverTargetsAnActiveCallWithoutRinging() {
        Call active = new Call(Call.STATE_ACTIVE), ringing = new Call(Call.STATE_RINGING);
        String activeID = CallRepository.add(active), ringingID = CallRepository.add(ringing);
        try {
            equal(ringingID, CallRepository.idForAction("answer"));
            CallRepository.remove(ringing);
            equal("", CallRepository.idForAction("answer"));
            equal(activeID, CallRepository.idForAction("end"));
        } finally {
            CallRepository.remove(ringing);
            CallRepository.remove(active);
        }
    }

    private static void repeatedAnswerPreservesActiveAndHeldCalls() {
        for (int state : new int[] {Call.STATE_ACTIVE, Call.STATE_HOLDING}) {
            Call call =
                    new Call(state) {
                        @Override
                        public void answer(int videoState) {
                            throw new AssertionError(
                                    "duplicate answer must not invoke Telecom again");
                        }
                    };
            String id = CallRepository.add(call);
            try {
                equal(
                        true,
                        CallRepository.execute(null, new AgentCommand("retry", "answer", id, ""))
                                .success);
                equal(state, call.getState());
            } finally {
                CallRepository.remove(call);
            }
        }
    }

    private static void rejectTargetsOnlyItsAuthenticatedCall() {
        Call other = new Call(Call.STATE_RINGING), target = new Call(Call.STATE_RINGING);
        CallRepository.add(other);
        String targetID = CallRepository.add(target);
        try {
            CloudCallTarget identity = new CloudCallTarget("call-7", UUID, 3, targetID);
            equal(targetID, identity.resolve("call-7", UUID, 3));
            equal("", identity.resolve("call-6", UUID, 3));
            equal("", identity.resolve("call-7", UUID, 2));
            equal(
                    true,
                    CallRepository.execute(null, new AgentCommand("7", "reject", targetID, ""))
                            .success);
            equal(Call.STATE_DISCONNECTED, target.getState());
            equal(Call.STATE_RINGING, other.getState());
        } finally {
            CallRepository.remove(target);
            CallRepository.remove(other);
        }
    }

    private static void eventsDriveOnlyTheirOwnCall() {
        equal(true, CloudCallTarget.owns("owned", "owned"));
        // Call waiting: the second call's ringing or ended must not drive or end the cloud call.
        equal(false, CloudCallTarget.owns("owned", "waiting"));
        // An outgoing call learns its Telecom ID from its first event; until then nothing belongs
        // to it.
        equal(false, CloudCallTarget.owns("", "waiting"));
        equal(false, CloudCallTarget.owns("", ""));
        equal(false, CloudCallTarget.owns("owned", ""));
    }

    private static void audioNeverLeaksAnotherCall() {
        Call call = new Call(Call.STATE_ACTIVE), second = new Call(Call.STATE_HOLDING);
        String id = CallRepository.add(call);
        try {
            equal(true, CallRepository.permitsPCM(id));
            equal(false, CallRepository.permitsPCM("another"));
            CallRepository.add(second);
            equal(true, CallRepository.permitsPCM(id));
            second.setStateForTest(Call.STATE_ACTIVE);
            equal(false, CallRepository.permitsPCM(id));
            CallRepository.remove(second);
            call.setStateForTest(Call.STATE_HOLDING);
            equal(false, CallRepository.permitsPCM(id));
        } finally {
            CallRepository.remove(second);
            CallRepository.remove(call);
        }
    }

    private static void earlyMediaNeedsTheOnlyUnansweredOutgoingCall() {
        Call call = new Call(Call.STATE_CONNECTING, Call.Details.DIRECTION_OUTGOING, "2025550199");
        Call incoming = new Call(Call.STATE_DIALING, Call.Details.DIRECTION_INCOMING, "2025550100");
        String id = CallRepository.add(call);
        try {
            for (int state :
                    new int[] {
                        Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_DIALING
                    }) {
                call.setStateForTest(state);
                equal(true, CallRepository.earlyMediaEligible(id));
            }
            CallRepository.add(incoming);
            equal(false, CallRepository.earlyMediaEligible(id));
            CallRepository.remove(incoming);
            for (int state :
                    new int[] {
                        Call.STATE_ACTIVE, Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED
                    }) {
                call.setStateForTest(state);
                equal(false, CallRepository.earlyMediaEligible(id));
            }
        } finally {
            CallRepository.remove(incoming);
            CallRepository.remove(call);
        }
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError("expected " + expected + " but was " + actual);
    }
}
