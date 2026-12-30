package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/** What a mock cannot say: whether servers that speak S3 accept what the blob store sends. */
class S3BlobStoreServersTest {

    @Nested
    class OnSeaweedFs extends Contract {
        OnSeaweedFs() {
            super(S3Server.SEAWEEDFS);
        }
    }

    @Nested
    class OnGarage extends Contract {
        OnGarage() {
            super(S3Server.GARAGE);
        }
    }

    @Nested
    class OnVersityGateway extends Contract {
        OnVersityGateway() {
            super(S3Server.VERSITYGW);
        }
    }
}

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class Contract {

    /** The smallest that S3 allows. */
    private static final int PART = 5 * 1024 * 1024;

    private final S3Server server;
    private GenericContainer<?> container;
    private Map<String, Object> settings;
    private S3Client client;

    Contract(S3Server server) {
        this.server = server;
    }

    @BeforeAll
    void start() throws Exception {
        container = server.container();
        container.start();
        settings = server.settings(container);
        client = S3Client.builder()
                .endpointOverride(URI.create((String) settings.get("endpoint"))).forcePathStyle(true)
                .serviceConfiguration(service -> service.chunkedEncodingEnabled(false))
                .region(Region.of(S3Server.REGION))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        (String) settings.get("accessKeyId"), (String) settings.get("secretAccessKey"))))
                .build();
        createBucket();
    }

    /** Some answer before all of their parts are ready. */
    private void createBucket() throws InterruptedException {
        for (Instant end = Instant.now().plusSeconds(60); ; Thread.sleep(500)) {
            try {
                if (client.listBuckets().buckets().isEmpty()) {
                    client.createBucket(request -> request.bucket(S3Server.BUCKET)
                            .createBucketConfiguration(where -> where.locationConstraint(S3Server.REGION)));
                }
                client.putObject(request -> request.bucket(S3Server.BUCKET).key("ready"), RequestBody.empty());
                return;
            } catch (SdkException e) {
                if (Instant.now().isAfter(end)) {
                    throw e;
                }
            }
        }
    }

    @AfterAll
    void stop() {
        client.close();
        container.stop();
    }

    private S3BlobStore store(String prefix) {
        var store = new S3BlobStore("s3", new OutboundNetwork(), new TemporaryFiles());
        Map<String, Object> config = new HashMap<>(settings);
        config.put("prefix", prefix);
        store.init(config, PART);
        return store;
    }

    private static byte[] bytes(int size) {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return bytes;
    }

    @ParameterizedTest(name = "{0} bytes")
    @ValueSource(ints = {0, 1, 200_000, PART, PART + 1, 2 * PART + 17})
    @DisplayName("what is written comes back")
    void writeAndRead(int size) throws Exception {
        S3BlobStore store = store("round-trip");
        byte[] content = bytes(size);

        BlobRef ref = store.write(BlobContent.of(content), "application/zip").ref();

        try (Blob blob = store.get(ref).orElseThrow()) {
            assertThat(blob.properties().size()).isEqualTo(size);
            assertThat(blob.inputStream().readAllBytes()).isEqualTo(content);
        }
        assertThat(store.delete(ref)).isTrue();
        assertThat(store.exists(ref)).isFalse();
        assertThat(store.get(ref)).isEmpty();
        assertThat(store.delete(ref)).isFalse();
    }

    @Test
    @DisplayName("more downloads at once than the client of the SDK allows by itself")
    void manyDownloads() throws Exception {
        S3BlobStore store = store("many");
        BlobRef ref = store.write(BlobContent.of(bytes(3_000_000)), "application/zip").ref();
        List<Blob> open = new ArrayList<>();
        try {
            for (int i = 0; i < 60; i++) {
                Blob blob = store.get(ref).orElseThrow();
                open.add(blob);
                assertThat(blob.inputStream().read()).isNotNegative();
            }
        } finally {
            for (Blob blob : open) {
                blob.close();
            }
        }
    }

    @Test
    @DisplayName("a visit finds blobs, foreign files and unfinished uploads, and nothing beside the prefix")
    void visit() {
        store("neighbour").write(BlobContent.of(bytes(3)), "text/plain");
        S3BlobStore store = store("visit");
        String blob = store.write(BlobContent.of(bytes(7)), "text/plain").ref().blobId();
        client.putObject(request -> request.bucket(S3Server.BUCKET).key("visit/readme.txt"),
                RequestBody.fromString("foreign"));
        String unfinished = "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11.bytes";
        String uploadId = client.createMultipartUpload(CreateMultipartUploadRequest.builder()
                .bucket(S3Server.BUCKET).key("visit/" + unfinished).build()).uploadId();
        client.uploadPart(request -> request.bucket(S3Server.BUCKET).key("visit/" + unfinished)
                        .uploadId(uploadId).partNumber(1),
                RequestBody.fromBytes(bytes(1234)));
        assertThat(store.register("this-installation")).containsExactly("this-installation");
        assertThat(store.register("another")).containsExactlyInAnyOrder("this-installation", "another");

        assertThat(visited(store, false)).containsExactlyInAnyOrder(
                "blob " + blob + " 7", "foreign readme.txt 7", "remains " + unfinished + " 1234");
        assertThat(visited(store, true)).hasSize(3);
        assertThat(visited(store, true)).as("the parts are gone").hasSize(2);
    }

    private static List<String> visited(S3BlobStore store, boolean remove) {
        List<String> found = new ArrayList<>();
        store.visit(new BlobStoreVisitor() {
            @Override
            public void blob(String blobId, long size, Instant writtenAt) {
                assertThat(writtenAt).isBetween(Instant.now().minusSeconds(600), Instant.now().plusSeconds(600));
                found.add("blob " + blobId + " " + size);
            }

            @Override
            public boolean remains(String name, long size, Instant writtenAt) {
                assertThat(writtenAt).isBetween(Instant.now().minusSeconds(600), Instant.now().plusSeconds(600));
                found.add("remains " + name + " " + size);
                return remove;
            }

            @Override
            public void foreign(String name, long size) {
                found.add("foreign " + name + " " + size);
            }
        });
        return found;
    }
}
