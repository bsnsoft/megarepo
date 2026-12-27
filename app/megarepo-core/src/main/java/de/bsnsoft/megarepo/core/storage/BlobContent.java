package de.bsnsoft.megarepo.core.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Something that is written into a blob store once, from beginning to end. It is never held in
 * memory, so its size is limited by the store alone.
 */
@FunctionalInterface
public interface BlobContent {

    void writeTo(OutputStream out) throws IOException;

    /** The stream is read by the first {@link #writeTo}, and not closed. */
    static BlobContent of(InputStream in) {
        return in::transferTo;
    }

    static BlobContent of(byte[] bytes) {
        return out -> out.write(bytes);
    }
}
