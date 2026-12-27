package de.bsnsoft.megarepo.storage.file;

import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Spreads blobs over a million directories, a thousand into each before the next one.
 *
 * <p>Each start continues with some other directory, whether or not there are blobs in it. The
 * place of a blob is part of its id, so nothing depends on the order, and to continue where the
 * last run ended somebody would have to count the blobs first.
 */
public class VolumeChapterAllocator {

    private static final int BLOBS_PER_CHAPTER = 1000;
    private static final int CHAPTERS_PER_VOLUME = 1000;
    private static final int VOLUMES = 1000;

    private final Path contentDir;
    private final long firstChapter;
    private final AtomicLong blobs = new AtomicLong();

    public VolumeChapterAllocator(Path contentDir) {
        this.contentDir = contentDir;
        this.firstChapter = ThreadLocalRandom.current().nextLong((long) VOLUMES * CHAPTERS_PER_VOLUME);
    }

    public Path allocate() {
        long index = firstChapter + blobs.getAndIncrement() / BLOBS_PER_CHAPTER;
        long chapter = index % CHAPTERS_PER_VOLUME;
        long volume = (index / CHAPTERS_PER_VOLUME) % VOLUMES;

        String volDir = String.format("vol-%02d", volume);
        String chapDir = String.format("chap-%03d", chapter);

        return contentDir.resolve(volDir).resolve(chapDir);
    }
}
