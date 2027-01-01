package moe.dov.telesim.phonecontrol;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * IDs of the commands that may run only once, one per line, synced to disk before they run. Results
 * live in memory: an ID found here without one was accepted by an earlier process.
 */
final class CommandJournal {
    static final int KEPT = 512;
    private final File file;
    private final Set<String> ids = new LinkedHashSet<>();
    private boolean loaded;

    /** The file is missing, damaged or half written: replace it instead of appending. */
    private boolean replace;

    CommandJournal(File file) {
        this.file = file;
    }

    synchronized boolean contains(String id) throws IOException {
        load();
        return ids.contains(id);
    }

    /** True once the new ID is on disk, false when it was accepted before. */
    synchronized boolean accept(String id) throws IOException {
        load();
        if (ids.contains(id)) return false;
        boolean whole = replace || ids.size() >= 2 * KEPT;
        replace = true; // Until the write below is known to be complete.
        if (whole) {
            Iterator<String> oldest = ids.iterator();
            for (int excess = ids.size() - (KEPT - 1); excess > 0; excess--) {
                oldest.next();
                oldest.remove();
            }
            replaceFile(ids.isEmpty() ? id + "\n" : String.join("\n", ids) + "\n" + id + "\n");
        } else {
            write(file, id + "\n", true);
        }
        replace = false;
        ids.add(id);
        return true;
    }

    private void load() throws IOException {
        if (loaded) return;
        if (!file.exists()) {
            replace = true;
        } else {
            String text =
                    new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
            replace = !text.endsWith("\n");
            for (String line : text.split("\n")) {
                if (line.matches("[0-9a-f]{8}-[0-9a-f-]{27,36}")) ids.add(line);
                else replace = true;
            }
        }
        loaded = true;
    }

    private void replaceFile(String text) throws IOException {
        File temporary = new File(file.getPath() + ".tmp");
        write(temporary, text, false);
        Files.move(
                temporary.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        // Makes the rename survive a power cut. A killed process does not need it, so a
        // file system that cannot sync a directory must not block every command.
        try (FileChannel directory =
                FileChannel.open(
                        file.getAbsoluteFile().getParentFile().toPath(), StandardOpenOption.READ)) {
            directory.force(true);
        } catch (IOException ignored) {
        }
    }

    private static void write(File target, String text, boolean append) throws IOException {
        try (FileOutputStream output = new FileOutputStream(target, append)) {
            output.write(text.getBytes(StandardCharsets.ISO_8859_1));
            output.getFD().sync();
        }
    }
}
