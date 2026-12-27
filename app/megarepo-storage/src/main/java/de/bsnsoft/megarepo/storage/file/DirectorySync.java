package de.bsnsoft.megarepo.storage.file;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Makes the names in a directory survive a crash; syncing a file only does that for its content.
 *
 * <p>The disk takes milliseconds for it, whether there is one new name or a hundred. So those who
 * wait at the same time share it: one sync covers everything that was there when it began.
 */
final class DirectorySync {

    private static final Logger log = LoggerFactory.getLogger(DirectorySync.class);
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    private final Path directory;
    private final AtomicLong changes = new AtomicLong();
    private final ReentrantLock syncing = new ReentrantLock();
    private long synced;

    DirectorySync(Path directory) {
        this.directory = directory;
    }

    Path directory() {
        return directory;
    }

    /** Returns when every change the caller has made in the directory is on the disk. */
    void await() {
        long mine = changes.incrementAndGet();
        syncing.lock();
        try {
            if (synced < mine) {
                long covered = changes.get();
                sync(directory);
                synced = covered;
            }
        } finally {
            syncing.unlock();
        }
    }

    /**
     * Windows has no such thing, and some network file systems refuse it. There, the file system
     * decides alone.
     */
    static void sync(Path directory) {
        if (WINDOWS) {
            return;
        }
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException e) {
            log.debug("Cannot sync the directory {}: {}", directory, e.toString());
        }
    }
}
