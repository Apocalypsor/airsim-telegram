package moe.dov.telesim.phonecontrol;

/** How long a hung-up call keeps the phone's own speaker quiet. */
public final class RemoteOutputTailTests {
    public static void main(String[] args) {
        RemoteOutputTail tail = new RemoteOutputTail();
        check(!tail.update("a", false, true, 10), "a live call needs no tail");
        check(tail.update("a", true, false, 20), "teardown keeps the output policy");
        check(tail.update("a", true, false, 2019), "for two seconds");
        check(!tail.update("a", true, true, 2020), "and no longer");
        check(!tail.update("a", true, true, 9000), "repeated callbacks cannot extend it");
        check(!tail.update("b", true, false, 9001), "another call is never muted");
        tail.update("a", false, true, 1);
        check(!tail.update("a", false, false, 2), "media loss is not a hangup");
        check(!tail.update("a", true, false, 3), "and ends ownership");
        tail.update("a", false, true, 1);
        check(!tail.update("", false, false, 2), "a second call or removal ends it");
        check(!tail.update("a", true, false, 3), "for good");
        tail.update("a", false, true, 1);
        tail.clear();
        check(!tail.update("a", true, false, 2), "service destruction ends it");
        System.out.println("RemoteOutputTailTests passed");
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
