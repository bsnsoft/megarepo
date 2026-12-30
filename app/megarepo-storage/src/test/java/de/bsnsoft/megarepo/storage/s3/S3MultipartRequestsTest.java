package de.bsnsoft.megarepo.storage.s3;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the client of AWS really sends. S3 refuses the parts of an upload that have another
 * checksum than the one it was told of in the beginning, and a mock would not notice.
 */
class S3MultipartRequestsTest {

    @TempDir
    private Path temporaryDirectory;

    private record Request(String method, String query, String announced, String trailer, String body) {}

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    @DisplayName("parts are sent with a checksum, which is announced before and confirmed in the end")
    void checksums() {
        upload(RequestChecksumCalculation.WHEN_SUPPORTED);

        Request create = only("POST", "uploads");
        assertEquals("CRC32", create.announced());
        assertTrue(only("PUT", "partNumber=1").trailer().contains("crc32"));
        assertTrue(only("POST", "uploadId").body().contains("<ChecksumCRC32>"));
    }

    /** Some servers do not know these checksums. The administrator has to switch them off for the client. */
    @Test
    @DisplayName("without them, none is announced either")
    void noChecksums() {
        upload(RequestChecksumCalculation.WHEN_REQUIRED);

        assertNull(only("POST", "uploads").announced());
        assertNull(only("PUT", "partNumber=1").trailer());
    }

    private void upload(RequestChecksumCalculation checksums) {
        try (S3Client client = S3Client.builder()
                .region(Region.EU_CENTRAL_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("id", "test")))
                .endpointOverride(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                .forcePathStyle(true)
                .requestChecksumCalculation(checksums)
                .build()) {
            new S3BlobStore("s3-test", client,
                    new S3BlobStoreConfig("bucket", "eu-central-1", "id", "test", null, "prefix/", true), 10,
                    new TemporaryFiles(temporaryDirectory))
                    .write(BlobContent.of("fifteen letters".getBytes(StandardCharsets.UTF_8)), "text/plain");
        }
    }

    private Request only(String method, String query) {
        List<Request> found = requests.stream()
                .filter(request -> request.method().equals(method) && request.query().contains(query)).toList();
        assertEquals(1, found.size(), () -> requests.toString());
        return found.getFirst();
    }

    private void answer(HttpExchange exchange) throws IOException {
        String query = String.valueOf(exchange.getRequestURI().getQuery());
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
        requests.add(new Request(exchange.getRequestMethod(), query,
                exchange.getRequestHeaders().getFirst("x-amz-checksum-algorithm"),
                exchange.getRequestHeaders().getFirst("x-amz-trailer"), body));
        exchange.getResponseHeaders().add("ETag", "\"etag\"");
        String answer = "";
        if (query.contains("partNumber")) {
            exchange.getResponseHeaders().add("x-amz-checksum-crc32", "AAAAAA==");
        } else if (query.contains("uploads")) {
            answer = "<InitiateMultipartUploadResult><UploadId>1</UploadId></InitiateMultipartUploadResult>";
        } else if (query.contains("uploadId")) {
            answer = "<CompleteMultipartUploadResult><ETag>etag</ETag></CompleteMultipartUploadResult>";
        }
        if (exchange.getRequestMethod().equals("HEAD")) {
            exchange.getResponseHeaders().add("Content-Length", "15");
            exchange.sendResponseHeaders(200, -1);
        } else {
            exchange.sendResponseHeaders(200, answer.isEmpty() ? -1 : answer.length());
            exchange.getResponseBody().write(answer.getBytes(StandardCharsets.UTF_8));
        }
        exchange.close();
    }
}
