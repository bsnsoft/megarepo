package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;

/** What an account needs in the bucket, by leaving out one permission at a time. The admin guide has the list. */
class S3PermissionsTest {

    private static final int PART = 5 * 1024 * 1024;
    private static final String USER = "ENVIRONMENTTEST0002";
    private static final String SECRET = "environment-test-user-secret-0002";

    /** As in the admin guide. */
    private static final List<String> ALL = List.of(
            "s3:ListBucket", "s3:ListBucketMultipartUploads", "s3:GetObject", "s3:PutObject", "s3:DeleteObject",
            "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts");

    private static GenericContainer<?> container;
    private static Map<String, Object> settings;
    private static S3Client owner;

    @BeforeAll
    static void start() throws Exception {
        container = S3Server.VERSITYGW.container();
        container.start();
        settings = S3Server.VERSITYGW.settings(container);
        owner = S3Client.builder()
                .endpointOverride(URI.create((String) settings.get("endpoint"))).forcePathStyle(true)
                .region(Region.of(S3Server.REGION))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        (String) settings.get("accessKeyId"), (String) settings.get("secretAccessKey"))))
                .build();
        owner.createBucket(request -> request.bucket(S3Server.BUCKET)
                .createBucketConfiguration(where -> where.locationConstraint(S3Server.REGION)));
        var created = container.execInContainer("versitygw", "admin", "--endpoint-url", "http://127.0.0.1:7070",
                "--region", S3Server.REGION,
                "--access", (String) settings.get("accessKeyId"), "--secret", (String) settings.get("secretAccessKey"),
                "create-user", "--access", USER, "--secret", SECRET, "--role", "user");
        assertThat(created.getExitCode()).as(created.getStdout() + created.getStderr()).isZero();
    }

    @AfterAll
    static void stop() {
        owner.close();
        container.stop();
    }

    private static void allow(Stream<String> permissions) {
        List<String> list = permissions.toList();
        String bucket = "arn:aws:s3:::" + S3Server.BUCKET;
        String statements = Map.of(bucket, true, bucket + "/*", false).entrySet().stream()
                .map(resource -> """
                        {"Effect": "Allow", "Principal": {"AWS": ["%s"]}, "Resource": "%s", "Action": [%s]}
                        """.formatted(USER, resource.getKey(), list.stream()
                        .filter(permission -> permission.startsWith("s3:ListBucket") == resource.getValue())
                        .map(permission -> '"' + permission + '"').collect(joining(","))))
                .filter(statement -> !statement.contains("[]"))
                .collect(joining(","));
        owner.putBucketPolicy(request -> request.bucket(S3Server.BUCKET)
                .policy("{\"Version\": \"2012-10-17\", \"Statement\": [" + statements + "]}"));
    }

    private static S3BlobStore store(String prefix) {
        Map<String, Object> config = new HashMap<>(settings);
        config.putAll(Map.of("accessKeyId", USER, "secretAccessKey", SECRET, "prefix", prefix));
        var store = new S3BlobStore("s3", new OutboundNetwork(), new TemporaryFiles());
        store.init(config, PART);
        return store;
    }

    /** What works, in one word each. */
    private static TreeSet<String> working(String prefix) {
        S3BlobStore store = store(prefix);
        var works = new TreeSet<String>();
        BlobRef[] stored = new BlobRef[1];
        attempt(works, "upload", () -> stored[0] = store.write(BlobContent.of(new byte[10]), "text/plain").ref());
        attempt(works, "large-upload", () -> store.write(BlobContent.of(new byte[PART + 1]), "text/plain"));
        if (stored[0] != null) {
            attempt(works, "download", () -> store.get(stored[0]).orElseThrow().close());
            attempt(works, "missing", () -> {
                if (store.exists(new BlobRef("s3", "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11"))) {
                    throw new MegaRepoException("It is not there");
                }
            });
            attempt(works, "delete", () -> {
                store.delete(stored[0]);
                if (exists(prefix + "/" + stored[0].blobId() + ".bytes")) {
                    throw new MegaRepoException("Still there");
                }
            });
        }
        attempt(works, "check", () -> store.visit(new Everything(new ArrayList<>())));
        attempt(works, "remove-parts", () -> {
            String key = prefix + "/1b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11.bytes";
            owner.createMultipartUpload(request -> request.bucket(S3Server.BUCKET).key(key));
            try {
                store.visit(new Everything(new ArrayList<>()));
            } finally {
                var left = owner.listMultipartUploads(request -> request.bucket(S3Server.BUCKET).prefix(prefix)).uploads();
                left.forEach(upload -> owner.abortMultipartUpload(request ->
                        request.bucket(S3Server.BUCKET).key(upload.key()).uploadId(upload.uploadId())));
                if (!left.isEmpty()) {
                    throw new MegaRepoException("The parts are still there");
                }
            }
        });
        return works;
    }

    private static boolean exists(String key) {
        return owner.listObjectsV2(request -> request.bucket(S3Server.BUCKET).prefix(key)).hasContents();
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void attempt(TreeSet<String> works, String what, Action action) {
        try {
            action.run();
            works.add(what);
        } catch (Exception e) {
            assertThat(e).as(what).isInstanceOf(MegaRepoException.class);
        }
    }

    private record Everything(List<String> found) implements BlobStoreVisitor {
        @Override
        public void blob(String blobId, long size, Instant writtenAt) {
            found.add(blobId);
        }

        @Override
        public boolean remains(String name, long size, Instant writtenAt) {
            return true;
        }

        @Override
        public void foreign(String name, long size) {
            found.add(name);
        }
    }

    @Test
    @DisplayName("with the permissions of the admin guide, everything works")
    void all() {
        allow(ALL.stream());

        assertThat(working("all")).containsExactlyInAnyOrder(
                "upload", "large-upload", "download", "missing", "delete", "check", "remove-parts");
    }

    /** Amazon answers a request for an object that is not there with 403 instead of 404 without s3:ListBucket. */
    @ParameterizedTest(name = "without {0}, only this works: {1}")
    @CsvSource({
        "s3:PutObject, check remove-parts",
        "s3:GetObject, upload check remove-parts",
        "s3:DeleteObject, upload large-upload download missing check remove-parts",
        "s3:ListBucket, upload large-upload download missing delete",
        "s3:ListBucketMultipartUploads, upload large-upload download missing delete check",
        "s3:ListMultipartUploadParts, upload large-upload download missing delete check",
        "s3:AbortMultipartUpload, upload large-upload download missing delete check"
    })
    void without(String permission, String works) {
        allow(ALL.stream().filter(other -> !other.equals(permission)));

        assertThat(working(permission.substring(3))).containsExactlyInAnyOrder(works.split(" "));
    }
}
