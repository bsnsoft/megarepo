package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreMetrics;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.storage.MultiDigestInputStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A blob store that behaves like the real ones where it matters here: a blob
 * exists only after its content was read to the end, and a failure while reading
 * arrives wrapped in an unchecked exception.
 */
class InMemoryBlobStore implements BlobStore {

    private record Entry(byte[] content, BlobProperties properties) {}

    private final Map<BlobRef, Entry> blobs = new ConcurrentHashMap<>();

    int count() {
        return blobs.size();
    }

    @Override
    public BlobRef store(InputStream data, Map<String, String> headers) {
        try {
            var digests = new MultiDigestInputStream(data);
            byte[] content = digests.readAllBytes();
            var ref = new BlobRef("default", UUID.randomUUID().toString());
            blobs.put(ref, new Entry(content, new BlobProperties(
                    content.length, headers.get("Content-Type"), digests.getChecksums(), Instant.now(), headers)));
            return ref;
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store blob", e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public BlobRef store(InputStream data, long size, Map<String, String> headers) {
        return store(data, headers);
    }

    @Override
    public Optional<Blob> get(BlobRef ref) {
        return Optional.ofNullable(blobs.get(ref))
                .map(entry -> new Blob(ref, new ByteArrayInputStream(entry.content()), entry.properties()));
    }

    @Override
    public boolean delete(BlobRef ref) {
        return blobs.remove(ref) != null;
    }

    @Override
    public boolean exists(BlobRef ref) {
        return blobs.containsKey(ref);
    }

    @Override
    public String getName() {
        return "default";
    }

    @Override
    public BlobStoreType getType() {
        return BlobStoreType.FILE;
    }

    @Override
    public BlobStoreMetrics getMetrics() {
        return new BlobStoreMetrics(blobs.size(), 0, null);
    }

    @Override
    public void init(Map<String, Object> config) {}

    @Override
    public void compact() {}
}
