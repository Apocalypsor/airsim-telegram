package moe.dov.telesim.phonecontrol;

import android.content.Context;

import java.util.concurrent.CountDownLatch;

public final class ContactNamesTests {
    private static final String NUMBER = "+15555550100";

    public static void main(String[] args) throws Exception {
        var context = new Context();
        LocalContacts.provider = () -> "Alex";
        equal("", ContactNames.find(context, NUMBER));
        equal(0, LocalContacts.queries.get());

        context.grant("android.permission.READ_CONTACTS");
        equal("Alex", ContactNames.find(context, NUMBER));
        // An alphanumeric sender maps to keypad digits and could match a stranger.
        equal("", ContactNames.find(context, "MyBank"));
        equal("", ContactNames.find(context, null));
        LocalContacts.provider = () -> NUMBER;
        equal("", ContactNames.find(context, NUMBER));
        LocalContacts.provider =
                () -> {
                    throw new SecurityException("revoked");
                };
        equal("", ContactNames.find(context, NUMBER));

        var release = new CountDownLatch(1);
        LocalContacts.provider =
                () -> {
                    release.await();
                    return "Late";
                };
        long started = System.nanoTime();
        equal("", ContactNames.find(context, NUMBER));
        int queries = LocalContacts.queries.get();
        equal("", ContactNames.find(context, NUMBER));
        equal("", ContactNames.find(context, NUMBER));
        if (System.nanoTime() - started > 2_000_000_000L)
            throw new AssertionError("a stuck provider held the event");
        equal(queries, LocalContacts.queries.get());

        release.countDown();
        LocalContacts.provider = () -> "Alex";
        String name = "";
        for (int attempt = 0; attempt < 50 && name.isEmpty(); attempt++) {
            name = ContactNames.find(context, NUMBER);
            Thread.sleep(20);
        }
        equal("Alex", name);
        System.out.println("ContactNamesTests passed");
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError("expected=" + expected + " actual=" + actual);
    }
}
