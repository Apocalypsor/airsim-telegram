package moe.dov.telesim.phonecontrol;

import android.content.Context;
import android.content.MemoryPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** The durable SMS queue on in-memory preferences: nothing lost, nothing sent twice. */
public final class SMSNotificationStoreTests {
    private static final String PHONE = "device-A";
    private static final long T = 100_000;
    private static int checks;

    public static void main(String[] args) throws Exception {
        upgradeFromVersion010();
        bindings();
        receiptTime();
        carrierPreviews();
        carrierAmbiguity();
        carrierCorrection();
        nativeFirst();
        lateNative();
        deliveredThenRestart();
        repeatedAndDualSIM();
        ambiguous();
        receivingLine();
        lateLine();
        sameIDOnDifferentLines();
        notificationOnly();
        identicalNativeIDs();
        distinctMessages();
        failedCommit();
        concurrentArrival();
        bounded();
        System.out.println("SMSNotificationStoreTests passed: " + checks + " checks (no SMS sent)");
    }

    private static JSONObject event(String id, boolean nativeSMS, long time, String sim)
            throws Exception {
        return new JSONObject()
                .put("delivery_id", id)
                .put("sender", "+85212345678")
                .put("content", "same text")
                .put("timestamp", java.time.Instant.ofEpochMilli(time).toString())
                .put("sim_slot", sim)
                .put("sms_source", nativeSMS ? "native" : "notification")
                .put("sms_received_at", time);
    }

    private static boolean put(
            StandaloneSMSStore store, String id, boolean nativeSMS, long time, long now, String sim)
            throws Exception {
        return store.ingest(event(id, nativeSMS, time, sim), PHONE, now);
    }

    private static JSONObject carrier(
            String id, boolean nativeSMS, String sender, String body, long time, String slot)
            throws Exception {
        return event(id, nativeSMS, time, slot)
                .put("sender", sender)
                .put(
                        "content",
                        nativeSMS
                                ? SMSNotificationFallback.unpad(body)
                                : SMSNotificationFallback.notificationBody(body, null));
    }

    private static int queued(StandaloneSMSStore store) throws Exception {
        return store.pending(PHONE).size();
    }

    private static JSONObject row(StandaloneSMSStore store, int index) throws Exception {
        return store.pending(PHONE).get(index);
    }

    private static String id(StandaloneSMSStore store, int index) throws Exception {
        return row(store, index).getString("delivery_id");
    }

    private static void upgradeFromVersion010() throws Exception {
        var context = new Context();
        var records = new JSONArray();
        for (String id : new String[] {"delivered", "refused", "waiting"}) {
            records.put(
                    new JSONObject()
                            .put("delivery_id", id)
                            .put("sender", "10086")
                            .put("content", "private " + id)
                            .put("sim_slot", "SIM 1")
                            .put("timestamp", "2026-12-30T10:00:00Z")
                            .put("received_at_ms", T)
                            .put("local_ack", false)
                            .put("cloud_device_id", PHONE)
                            .put("cloud_sent", id.equals("delivered"))
                            .put("cloud_rejected", id.equals("refused")));
        }
        var preferences = context.getSharedPreferences("standalone_sms", 0);
        preferences.edit().putString("records", records.toString()).commit();
        var store = new StandaloneSMSStore(context);
        check(
                queued(store) == 1 && id(store, 0).equals("waiting"),
                "only the message that never arrived is sent");
        check(row(store, 0).getString("content").equals("private waiting"), "it keeps its text");
        long later = T + 3 * SMSNotificationFallback.RETAIN_MS;
        for (String id : new String[] {"delivered", "refused"}) {
            check(
                    !put(store, id, true, T, later, "SIM 1"),
                    id + " must not be sent again by an inbox scan");
        }
        check(
                queued(new StandaloneSMSStore(context.reopen())) == 1,
                "the queue survives the clean-up");
        String saved = preferences.getString("records", "");
        check(
                !saved.contains("private delivered") && !saved.contains("private refused"),
                "finished texts are erased");
    }

    private static void bindings() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        check(!store.ingest(event("unbound", true, T, "SIM 1"), "", T), "no server is bound");
        put(store, "bound", true, T + 10_000, T + 10_000, "SIM 1");
        store = new StandaloneSMSStore(context.reopen());
        check(
                !put(store, "unbound", true, T, T + 20_000, "SIM 1"),
                "binding does not upload what came before");
        check(
                queued(store) == 1 && store.pending("device-B").isEmpty(),
                "another binding cannot send an old queue");
        store.remove("bound");
        check(queued(store) == 0, "a delivered message leaves the queue");
        store.remove("bound");
        check(
                !put(store, "bound", true, T + 10_000, T + 30_000, "SIM 1"),
                "a replay of it is recognised");
    }

    private static void receiptTime() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        store.ingest(
                event("delayed", true, T, "SIM 1").put("timestamp", "2020-01-01T00:00:00Z"),
                PHONE,
                T);
        check(
                row(store, 0).getLong("received_at_ms") == T
                        && row(store, 0).getString("timestamp").equals("2020-01-01T00:00:00Z"),
                "carrier and arrival time differ");
    }

    private static void carrierPreviews() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        String body = "小知还在成长中。。";
        for (int i = 0; i < 6; i++) {
            long time = T + i * 10_000;
            long previewAt = time + (i == 5 ? 2_000 : 5_900);
            String prefix = i == 0 ? "" : "[" + (i + 1) + "条]";
            check(
                    store.ingest(
                            carrier("pdu" + i, true, "10000", body + "\0".repeat(9), time, "SIM 2"),
                            PHONE,
                            time),
                    "one upload per PDU");
            check(
                    !store.ingest(
                            carrier("preview" + i, false, "中国电信", prefix + body, previewAt, ""),
                            PHONE,
                            previewAt),
                    "the MIUI preview adds nothing");
            check(
                    id(store, i).equals("pdu" + i)
                            && row(store, i).getString("sender").equals("10000")
                            && row(store, i).getString("sim_slot").equals("SIM 2"),
                    "native ID, sender and SIM stay");
            check(
                    row(store, i).getString("content").equals(body),
                    "no trailing NUL or notification counter");
        }
        check(queued(store) == 6, "six separate repeated SMS, no duplicates");
    }

    private static void carrierAmbiguity() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        store.ingest(carrier("n1", true, "10000", "余额", T, "SIM 1"), PHONE, T);
        store.ingest(carrier("n2", true, "10001", "余额", T + 200, "SIM 2"), PHONE, T + 200);
        check(
                store.ingest(carrier("p", false, "中国电信", "[2条]余额", T + 300, ""), PHONE, T + 300),
                "two carrier numbers are ambiguous");
        check(
                !store.ingest(
                        carrier("p2", false, "中国电信", "[2条]余额", T + 400, "SIM 2"), PHONE, T + 400),
                "the SIM resolves it");
        check(
                store.ingest(carrier("p3", false, "Alice", "余额", T + 500, ""), PHONE, T + 500),
                "a display name is not a match for a numeric sender by body alone");
        check(
                store.ingest(carrier("p4", false, "中国电信", "余额", T + 600, "SIM 2"), PHONE, T + 600),
                "different explicit SIM cannot match the remaining native receipt");
        check(
                store.ingest(carrier("p5", false, "中国电信", "账单", T + 700, ""), PHONE, T + 700),
                "different content is a different SMS");
        check(
                store.ingest(carrier("p6", false, "中国电信", "余额", T + 6_001, ""), PHONE, T + 6_001),
                "a stale receipt is not evidence");
        check(
                queued(store) == 7 && row(store, 1).getString("sender").equals("10001"),
                "nothing is discarded by a guess");
    }

    private static void carrierCorrection() throws Exception {
        for (boolean delivered : new boolean[] {false, true}) {
            var context = new Context();
            var store = new StandaloneSMSStore(context);
            store.ingest(carrier("p", false, "中国电信", "[6条]账单", T, "SIM 2"), PHONE, T);
            if (delivered) store.remove("p");
            store = new StandaloneSMSStore(context.reopen());
            boolean changed =
                    store.ingest(
                            carrier("n", true, "10000", "账单\0", T - 2_000, ""), PHONE, T + 30_000);
            check(
                    changed != delivered,
                    "a late number corrects a waiting message, and never repeats a delivered one");
            if (delivered) check(queued(store) == 0, "address correction never alerts twice");
            else
                check(
                        id(store, 0).equals("p")
                                && row(store, 0).getString("sender").equals("10000")
                                && row(store, 0).getString("sim_slot").equals("SIM 2"),
                        "stable ID, real number, known SIM");
        }
    }

    private static void nativeFirst() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        check(put(store, "native", true, T, T, "SIM 2"), "native delivery");
        check(!put(store, "notification", false, T + 500, T + 500, ""), "no second publication");
        check(
                queued(store) == 1
                        && id(store, 0).equals("native")
                        && row(store, 0).getString("sim_slot").equals("SIM 2"),
                "one native row with its SIM");
    }

    private static void lateNative() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        put(store, "notification", false, T + 500, T + 500, "");
        check(put(store, "native", true, T, T + 30_000, "SIM 2"), "late native adds the SIM");
        check(
                queued(store) == 1
                        && id(store, 0).equals("notification")
                        && row(store, 0).getString("sim_slot").equals("SIM 2"),
                "same message, now with its SIM");
        check(!put(store, "native", true, T, T + 31_000, "SIM 2"), "broadcast and scanner replay");
    }

    private static void deliveredThenRestart() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        put(store, "notification", false, T, T, "");
        store.remove("notification");
        store = new StandaloneSMSStore(context.reopen());
        check(
                !put(store, "native", true, T, T + 60_000, "SIM 2"),
                "restart keeps the correlation after delivery");
        check(!put(store, "native", true, T, T + 61_000, "SIM 2"), "scanner replay");
        check(
                !put(store, "notification", false, T, T + 62_000, ""),
                "notification repost after restart");
        check(queued(store) == 0, "nothing is sent again");
    }

    private static void repeatedAndDualSIM() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        put(store, "n1", true, T, T, "SIM 1");
        put(store, "p1", false, T, T, "");
        check(
                put(store, "n2", true, T + 1000, T + 1000, "SIM 2"),
                "second native message on other SIM");
        put(store, "p2", false, T + 1000, T + 1000, "");
        check(
                queued(store) == 2 && row(store, 1).getString("sim_slot").equals("SIM 2"),
                "two real messages survive four observations");
        check(
                put(store, "n3", true, T + 2000, T + 2000, "SIM 2"),
                "same SIM repeated body also survives");
    }

    private static void receivingLine() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        put(store, "preview", false, T, T, "");
        var full =
                event("broadcast", true, T, "SIM 2")
                        .put("sim_number", "+8613800000000")
                        .put("sim_sub_id", 0);
        check(store.ingest(full, PHONE, T + 500), "native line enriches a matching preview once");
        store = new StandaloneSMSStore(context.reopen());
        check(!put(store, "broadcast", true, T, T + 600, ""), "sparse replay cannot erase it");
        check(
                id(store, 0).equals("preview")
                        && row(store, 0).getString("sim_slot").equals("SIM 2"),
                "line kept");
        var saved = context.getSharedPreferences("standalone_sms", 0);
        check(
                !(saved.getString("notification_receipts_v1", "") + saved.getString("records", ""))
                        .contains("13800000000"),
                "the subscriber number is never stored");
    }

    private static void lateLine() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        put(store, "inbox", true, T, T, "");
        check(put(store, "inbox", true, T, T + 1000, "SIM 2"), "a later scan may know the SIM");
        store.remove("inbox");
        store = new StandaloneSMSStore(context.reopen());
        var full =
                event("inbox", true, T, "SIM 2")
                        .put("sim_sub_id", 42)
                        .put("sim_number", "+8613800000000");
        check(!store.ingest(full, PHONE, T + 2000), "after delivery it changes nothing");
        check(
                !store.ingest(full.put("sim_number", "13800000000"), PHONE, T + 3000),
                "equivalent national format is not a different line");
        check(queued(store) == 0, "do not resurrect a delivered message");
    }

    private static void sameIDOnDifferentLines() throws Exception {
        for (String key : new String[] {"sim_sub_id", "sim_number"}) {
            var context = new Context();
            var store = new StandaloneSMSStore(context);
            var first =
                    event("shared", true, T, "SIM 1")
                            .put(key, key.equals("sim_number") ? "+12025550101" : 20);
            var second =
                    event("shared", true, T, "SIM 1")
                            .put(key, key.equals("sim_number") ? "+12025550102" : 21);
            store.ingest(first, PHONE, T);
            check(
                    store.ingest(second, PHONE, T) && !id(store, 1).equals("shared"),
                    "same ID but different " + key + " is distinct");
            store = new StandaloneSMSStore(context.reopen());
            check(
                    !store.ingest(second, PHONE, T + 100) && !store.ingest(first, PHONE, T + 100),
                    "both identities survive restart for " + key);
            check(
                    !store.ingest(
                            event("preview", false, T, "").put(key, second.get(key)),
                            PHONE,
                            T + 200),
                    "cross-channel matching uses " + key);
            check(queued(store) == 2, "retain both receiving lines");
        }
    }

    private static void ambiguous() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        put(store, "n1", true, T, T, "SIM 1");
        put(store, "n2", true, T + 500, T + 500, "SIM 2");
        check(
                put(store, "unknown", false, T + 500, T + 500, ""),
                "ambiguous notification is not discarded");
        check(
                !put(store, "known", false, T + 500, T + 500, "SIM 2"),
                "explicit notification SIM matches safely");
        check(queued(store) == 3, "conservative ambiguity keeps data");
    }

    private static void notificationOnly() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        put(store, "p1", false, T, T, "");
        store = new StandaloneSMSStore(context.reopen());
        check(!put(store, "p1", false, T, T + 1000, ""), "persistent exact repost dedup");
        check(
                put(store, "p2", false, T + 1000, T + 1000, ""),
                "no five minute same-body suppression");
        check(queued(store) == 2, "notification-only messages preserved");
    }

    private static void identicalNativeIDs() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        put(store, "shared", true, T, T, "SIM 1");
        check(
                put(store, "shared", true, T, T, "SIM 2"),
                "same carrier timestamp on two SIMs cannot collapse");
        String alias = id(store, 1);
        check(
                !alias.equals("shared") && !alias.contains("SIM") && !alias.endsWith("-2"),
                "alias does not expose slot");
        store = new StandaloneSMSStore(context.reopen());
        for (String sim : new String[] {"SIM 1", "SIM 2"}) {
            check(!put(store, "shared", true, T, T + 30_000, sim), sim + " replay after collision");
            check(
                    !put(store, "notice " + sim, false, T, T + 30_000, sim),
                    sim + " notification correlates separately");
        }
        check(queued(store) == 2 && id(store, 1).equals(alias), "both real messages remain queued");
    }

    private static void distinctMessages() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        put(store, "p1", false, T, T, "");
        check(put(store, "n1", true, T + 6000, T + 30_000, "SIM 1"), "different receipt time");
        check(
                store.ingest(event("n2", true, T, "SIM 1").put("sender", "10010"), PHONE, T),
                "different sender");
        check(
                store.ingest(event("n3", true, T, "SIM 1").put("content", "different"), PHONE, T),
                "different body");
        check(queued(store) == 4, "all kept");
    }

    private static void failedCommit() throws Exception {
        var context = new Context();
        var store = new StandaloneSMSStore(context);
        MemoryPreferences.failCommit = true;
        try {
            put(store, "p1", false, T, T, "");
            throw new AssertionError("commit failure hidden");
        } catch (IllegalStateException expected) {
            checks++;
        }
        MemoryPreferences.failCommit = false;
        check(
                put(store, "n1", true, T, T, "SIM 1") && queued(store) == 1,
                "failed save did not consume correlation");
    }

    private static void concurrentArrival() throws Exception {
        var store = new StandaloneSMSStore(new Context());
        var start = new CountDownLatch(1);
        var error = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            boolean nativeSMS = i == 0;
            threads[i] =
                    new Thread(() -> {
                        try {
                            start.await();
                            put(
                                    store,
                                    nativeSMS ? "n" : "p",
                                    nativeSMS,
                                    T,
                                    T,
                                    nativeSMS ? "SIM 1" : "");
                        } catch (Throwable failure) {
                            error.set(failure);
                        }
                    });
            threads[i].start();
        }
        start.countDown();
        for (var thread : threads) thread.join();
        if (error.get() != null) throw new AssertionError(error.get());
        check(
                queued(store) == 1 && row(store, 0).getString("sim_slot").equals("SIM 1"),
                "concurrent paths use one durable identity");
    }

    private static void bounded() throws Exception {
        var context = new Context();
        var preferences = context.getSharedPreferences("standalone_sms", 0);
        var store = new StandaloneSMSStore(context);
        for (int i = 0; i < 513; i++)
            store.ingest(event("m" + i, true, T, "SIM 1").put("content", "text " + i), PHONE, T);
        check(queued(store) == 512 && id(store, 0).equals("m1"), "the oldest message makes room");
        check(
                !store.ingest(event("m0", true, T, "SIM 1").put("content", "text 0"), PHONE, T),
                "and does not come back");
        String receipts = preferences.getString("notification_receipts_v1", "");
        check(new JSONArray(receipts).length() == 512, "receipt ledger bounded");
        check(
                !receipts.contains("text ") && !receipts.contains("85212345678"),
                "ledger does not duplicate SMS plaintext");
        long later = T + SMSNotificationFallback.RETAIN_MS + 1;
        put(store, "later", true, later, later, "SIM 1");
        check(
                new JSONArray(preferences.getString("notification_receipts_v1", "")).length() == 1,
                "old receipts expire");
    }

    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }
}
