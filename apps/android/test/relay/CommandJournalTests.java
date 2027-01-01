package moe.dov.telesim.phonecontrol;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

public final class CommandJournalTests {
    static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        File directory = Files.createTempDirectory("telesim-journal").toFile();
        File file = new File(directory, "journal");
        String first = UUID.randomUUID().toString(), second = UUID.randomUUID().toString();
        var journal = new CommandJournal(file);
        check(
                !journal.contains(first) && journal.accept(first) && journal.accept(second),
                "new IDs are accepted");
        check(!journal.accept(first), "an ID is accepted once");
        var reloaded = new CommandJournal(file);
        check(
                reloaded.contains(first) && !reloaded.accept(second),
                "a new process knows accepted IDs");

        // The phone lost power inside the last line: complete lines count, later appends stay
        // readable.
        byte[] bytes = Files.readAllBytes(file.toPath());
        Files.write(file.toPath(), java.util.Arrays.copyOf(bytes, bytes.length - 20));
        String third = UUID.randomUUID().toString();
        reloaded = new CommandJournal(file);
        check(
                reloaded.contains(first) && !reloaded.contains(second) && reloaded.accept(third),
                "truncated file");
        reloaded = new CommandJournal(file);
        check(
                reloaded.contains(first) && reloaded.contains(third),
                "an append after damage is not glued to it");
        Files.write(file.toPath(), new byte[] {0, (byte) 0xff, '\n'});
        check(
                new CommandJournal(file).accept(first) && new CommandJournal(file).contains(first),
                "garbage is replaced");
        Files.write(file.toPath(), new byte[0]);
        check(
                new CommandJournal(file).accept(first) && new CommandJournal(file).contains(first),
                "empty file");

        journal = new CommandJournal(file);
        String last = "";
        for (int index = 0; index < 3 * CommandJournal.KEPT; index++)
            journal.accept(last = UUID.randomUUID().toString());
        int lines =
                new String(Files.readAllBytes(file.toPath()), StandardCharsets.US_ASCII)
                        .split("\n")
                        .length;
        check(
                lines >= CommandJournal.KEPT && lines <= 2 * CommandJournal.KEPT,
                "bounded, lines=" + lines);
        reloaded = new CommandJournal(file);
        check(reloaded.contains(last) && !reloaded.contains(first), "the newest IDs are kept");

        var broken = new CommandJournal(new File(directory, "missing/journal"));
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                broken.accept(first);
                throw new AssertionError("a failed write must not accept");
            } catch (IOException expected) {
            }
        }
        check(
                new File(directory, "missing").mkdir() && broken.accept(first),
                "works again once the disk does");
        System.out.println("CommandJournalTests passed");
    }
}
