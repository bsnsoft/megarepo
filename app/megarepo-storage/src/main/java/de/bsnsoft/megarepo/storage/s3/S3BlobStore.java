package de.bsnsoft.megarepo.storage.s3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobProperties;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.StoredBlob;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import de.bsnsoft.megarepo.storage.MultiDigestOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.BufferedOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class S3BlobStore implements BlobStore, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(S3BlobStore.class);

    private static final String BYTES_SUFFIX = ".bytes";
    private static final String PROPERTIES_SUFFIX = ".properties";
    private static final String INSTALLATIONS = "installations/";
    private static final Pattern BLOB_NAME = Pattern.compile(
            "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(\\.bytes|\\.properties)");
    private static final int BUFFER_SIZE = 64 * 1024;

    /**
     * For requests without much content, including the repetitions by the client. A server that
     * accepts connections and does not answer would hold every request for a minute and a half
     * otherwise, and with it the threads that serve all other repositories. Reading and writing
     * begins with such a request.
     */
    private static final AwsRequestOverrideConfiguration SHORT = AwsRequestOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(30))
            .build();

    /** For tidying up after an upload that has failed, while the client waits for the answer. */
    private static final AwsRequestOverrideConfiguration VERY_SHORT = AwsRequestOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(5))
            .build();

    private final String name;
    private final OutboundNetwork network;
    private final TemporaryFiles temporaryFiles;
    private final ObjectMapper objectMapper;

    private S3BlobStoreConfig config;
    private OutboundS3HttpClient httpClient;
    private S3Client s3Client;
    private MultipartUploads multipartUploads;

    public S3BlobStore(String name, OutboundNetwork network, TemporaryFiles temporaryFiles) {
        this.name = name;
        this.network = network;
        this.temporaryFiles = temporaryFiles;
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.objectMapper.registerModule(new ParameterNamesModule());
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    // Visible for testing
    S3BlobStore(
            String name, S3Client s3Client, S3BlobStoreConfig config, long partSize, TemporaryFiles temporaryFiles) {
        this(name, new OutboundNetwork(), temporaryFiles);
        this.s3Client = s3Client;
        this.config = config;
        this.multipartUploads = new MultipartUploads(s3Client, config.bucket(), partSize);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public BlobStoreType getType() {
        return BlobStoreType.S3;
    }

    @Override
    public void init(Map<String, Object> config) {
        init(config, MultipartUploads.PART_SIZE);
    }

    // Visible for testing
    void init(Map<String, Object> config, long partSize) {
        this.config = S3BlobStoreConfig.fromMap(config);

        this.httpClient = new OutboundS3HttpClient(network, this.config.useOutboundProxy());
        S3ClientBuilder builder = S3Client.builder()
                .httpClient(httpClient)
                .region(Region.of(this.config.region()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(this.config.accessKeyId(), this.config.secretAccessKey())));

        if (this.config.endpoint() != null && !this.config.endpoint().isBlank()) {
            // Not Amazon, as a rule. The client would wrap the content in chunks with signatures of
            // their own, with the checksum behind them, and not every server can read that: Garage
            // refuses it. Without chunks the checksums are in the headers, where a server that does
            // not know them ignores them. The client has to read the content twice for that.
            builder.endpointOverride(URI.create(this.config.endpoint())).forcePathStyle(true)
                    .serviceConfiguration(service -> service.chunkedEncodingEnabled(false));
        }

        this.s3Client = builder.build();
        this.multipartUploads = new MultipartUploads(s3Client, this.config.bucket(), partSize);
    }

    /** Closes its connections. Not for a blob store in use: that ends the downloads that are running. */
    @Override
    public void close() {
        s3Client.close();
        httpClient.close(); // The client only closes one that it has made itself.
    }

    @Override
    public StoredBlob write(BlobContent content, String contentType) {
        String uuid = UUID.randomUUID().toString();
        String bytesKey = config.resolveKey(uuid, BYTES_SUFFIX);
        String propsKey = config.resolveKey(uuid, PROPERTIES_SUFFIX);

        // S3 wants to know the length before the first byte, and the checksums are only
        // known after the last one. So the content goes through a local file: it may be
        // larger than the heap, and a transfer that breaks off never reaches the bucket.
        Path spoolFile = null;
        boolean uploading = false;
        boolean stored = false;
        try {
            spoolFile = temporaryFiles.create("s3-");
            BlobProperties properties = spool(spoolFile, content, contentType);
            byte[] propsBytes = objectMapper.writeValueAsBytes(properties);

            // The object with the content is the blob. It comes last, so a blob that is
            // there is complete.
            uploading = true;
            s3Client.putObject(putRequest(propsKey, "application/json").toBuilder().overrideConfiguration(SHORT).build(),
                    RequestBody.fromBytes(propsBytes));
            if (multipartUploads.isWorthIt(properties.size())) {
                multipartUploads.upload(bytesKey, contentType, spoolFile, properties.size());
            } else {
                s3Client.putObject(putRequest(bytesKey, contentType), RequestBody.fromFile(spoolFile));
            }
            stored = true;

            return new StoredBlob(new BlobRef(name, uuid), properties);

        } catch (IOException e) {
            throw new MegaRepoException("Failed to store blob in S3", e);
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while storing blob: " + e.getMessage(), e);
        } finally {
            deleteSpoolFile(spoolFile);
            if (uploading && !stored) {
                removeRemains(uuid);
            }
        }
    }

    private static BlobProperties spool(Path file, BlobContent content, String contentType) throws IOException {
        try (var out = Files.newOutputStream(file);
                var digests = new MultiDigestOutputStream(out);
                var buffered = new BufferedOutputStream(digests, BUFFER_SIZE)) {
            content.writeTo(buffered);
            buffered.flush();
            return new BlobProperties(digests.size(), contentType, digests.checksums(), Instant.now(),
                    Map.of("Content-Type", contentType));
        }
    }

    private PutObjectRequest putRequest(String key, String contentType) {
        return PutObjectRequest.builder()
                .bucket(config.bucket())
                .key(key)
                .contentType(contentType)
                .build();
    }

    /** What failed may have arrived all the same. If this fails as well, {@link #visit} finds it. */
    private void removeRemains(String uuid) {
        try {
            deleteObject(config.resolveKey(uuid, BYTES_SUFFIX), VERY_SHORT);
            deleteObject(config.resolveKey(uuid, PROPERTIES_SUFFIX), VERY_SHORT);
        } catch (SdkException e) {
            log.debug("Could not remove {} after a failed store: {}", uuid, e.getMessage());
        }
    }

    private static void deleteSpoolFile(Path spoolFile) {
        if (spoolFile == null) {
            return;
        }
        try {
            Files.deleteIfExists(spoolFile);
        } catch (IOException e) {
            log.warn("Could not delete temporary file {}: {}", spoolFile, e.getMessage());
        }
    }

    @Override
    public Optional<Blob> get(BlobRef ref) {
        String bytesKey = config.resolveKey(ref.blobId(), BYTES_SUFFIX);
        String propsKey = config.resolveKey(ref.blobId(), PROPERTIES_SUFFIX);

        try {
            // Read properties first
            GetObjectRequest propsRequest = GetObjectRequest.builder()
                    .bucket(config.bucket())
                    .key(propsKey)
                    .overrideConfiguration(SHORT)
                    .build();
            byte[] propsBytes;
            try (InputStream propsStream = s3Client.getObject(propsRequest)) {
                propsBytes = propsStream.readAllBytes();
            }
            BlobProperties properties = objectMapper.readValue(propsBytes, BlobProperties.class);

            // Stream blob bytes
            GetObjectRequest bytesRequest = GetObjectRequest.builder()
                    .bucket(config.bucket())
                    .key(bytesKey)
                    .build();
            InputStream blobStream = new ObjectStream(s3Client.getObject(bytesRequest));

            return Optional.of(new Blob(ref, blobStream, properties));

        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (IOException e) {
            throw new MegaRepoException("Failed to read blob from S3", e);
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while reading blob: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean delete(BlobRef ref) {
        try {
            boolean existed = exists(ref);
            // Also if the content is gone already: an earlier attempt may have ended in between.
            deleteObject(config.resolveKey(ref.blobId(), BYTES_SUFFIX), SHORT);
            deleteObject(config.resolveKey(ref.blobId(), PROPERTIES_SUFFIX), SHORT);
            return existed;
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while deleting blob: " + e.getMessage(), e);
        }
    }

    private void deleteObject(String key, AwsRequestOverrideConfiguration patience) {
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(config.bucket()).key(key).overrideConfiguration(patience).build());
    }

    @Override
    public boolean exists(BlobRef ref) {
        String bytesKey = config.resolveKey(ref.blobId(), BYTES_SUFFIX);

        try {
            s3Client.headObject(HeadObjectRequest.builder()
                    .bucket(config.bucket())
                    .key(bytesKey)
                    .overrideConfiguration(SHORT)
                    .build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while checking blob existence: " + e.getMessage(), e);
        }
    }

    /** S3 has no concept of it. */
    @Override
    public Optional<Long> availableSpace() {
        return Optional.empty();
    }

    @Override
    public void visit(BlobStoreVisitor visitor) {
        try {
            forEachObject("", new Listing(visitor));
            multipartUploads.forEachUnfinished(config.resolveKey("", ""), (key, size, lastWritten) ->
                    // Those of anybody else are none of our business, and not even worth a mention.
                    BLOB_NAME.matcher(objectName(key)).matches()
                            && visitor.remains(objectName(key), size, lastWritten));
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while listing blobs: " + e.getMessage(), e);
        }
    }

    /** The key without the prefix of this store. */
    private String objectName(String key) {
        return key.substring(config.resolveKey("", "").length());
    }

    /** Sorts the objects by what they are. S3 lists them by name, so a blob comes before its properties. */
    private final class Listing implements Consumer<S3Object> {

        private final BlobStoreVisitor visitor;
        private String lastBlob;

        Listing(BlobStoreVisitor visitor) {
            this.visitor = visitor;
        }

        @Override
        public void accept(S3Object object) {
            String objectName = objectName(object.key());
            Matcher blobName = BLOB_NAME.matcher(objectName);
            if (!blobName.matches()) {
                if (!objectName.startsWith(INSTALLATIONS)) {
                    visitor.foreign(objectName, object.size());
                }
                return;
            }
            String uuid = blobName.group(1);
            if (blobName.group(2).equals(BYTES_SUFFIX)) {
                lastBlob = uuid;
                visitor.blob(uuid, object.size(), object.lastModified());
            } else if (!uuid.equals(lastBlob) && !exists(new BlobRef(name, uuid))
                    && visitor.remains(objectName, object.size(), object.lastModified())) {
                deleteObject(object.key(), SHORT);
            }
        }
    }

    private void forEachObject(String prefix, Consumer<S3Object> action) {
        String continuationToken = null;
        do {
            ListObjectsV2Response page = s3Client.listObjectsV2(ListObjectsV2Request.builder()
                    .bucket(config.bucket())
                    .prefix(config.resolveKey(prefix, ""))
                    .continuationToken(continuationToken)
                    .build());
            page.contents().forEach(action);
            continuationToken = Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null;
        } while (continuationToken != null);
    }

    @Override
    public Set<String> register(String installationId) {
        try {
            Set<String> notes = notes();
            if (notes.contains(installationId)) {
                return notes;
            }
            s3Client.putObject(putRequest(config.resolveKey(INSTALLATIONS + installationId, ""), "text/plain"),
                    RequestBody.empty());
            return notes();
        } catch (SdkException e) {
            throw new MegaRepoException("S3 error while registering in the bucket: " + e.getMessage(), e);
        }
    }

    private Set<String> notes() {
        Set<String> notes = new HashSet<>();
        forEachObject(INSTALLATIONS, object ->
                notes.add(object.key().substring(object.key().lastIndexOf('/') + 1)));
        return notes;
    }

    /**
     * An object being read. Closing it before the end drops the connection.
     *
     * <p>By default the HTTP client reads the rest of the object on close, to be able
     * to reuse the connection. For a HEAD request on a 1 GB artifact, where the stream
     * is opened and closed without reading, that would download the whole gigabyte.
     */
    private static final class ObjectStream extends FilterInputStream {

        private final ResponseInputStream<GetObjectResponse> object;
        private boolean atEnd;

        ObjectStream(ResponseInputStream<GetObjectResponse> object) {
            super(object);
            this.object = object;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            atEnd = value < 0;
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = super.read(buffer, offset, length);
            atEnd = count < 0;
            return count;
        }

        @Override
        public void close() throws IOException {
            if (atEnd) {
                super.close();
            } else {
                object.abort();
            }
        }
    }
}
