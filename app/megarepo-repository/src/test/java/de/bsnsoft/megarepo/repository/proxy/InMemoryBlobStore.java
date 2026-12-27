package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.StoredBlob;
import de.bsnsoft.megarepo.storage.MultiDigestOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
    public StoredBlob write(BlobContent content, String contentType) {
        var bytes = new ByteArrayOutputStream();
        var digests = new MultiDigestOutputStream(bytes);
        try {
            content.writeTo(digests);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store blob", e);
        }
        var ref = new BlobRef("default", UUID.randomUUID().toString());
        var properties = new BlobProperties(
                digests.size(), contentType, digests.checksums(), Instant.now(), Map.of("Content-Type", contentType));
        blobs.put(ref, new Entry(bytes.toByteArray(), properties));
        return new StoredBlob(ref, properties);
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
    public Optional<Long> availableSpace() {
        return Optional.empty();
    }

    @Override
    public void init(Map<String, Object> config) {}

    @Override
    public void visit(BlobStoreVisitor visitor) {
        blobs.forEach((ref, entry) ->
                visitor.blob(ref.blobId(), entry.content().length, entry.properties().createdAt()));
    }

    @Override
    public Set<String> register(String installationId) {
        return Set.of(installationId);
    }
}
