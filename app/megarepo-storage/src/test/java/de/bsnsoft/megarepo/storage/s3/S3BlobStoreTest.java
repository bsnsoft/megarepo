package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.storage.Blob;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStoreType;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class S3BlobStoreTest {

    @TempDir
    private Path temporaryDirectory;

    private S3Client s3Client;
    private S3BlobStore store;
    private S3BlobStoreConfig config;

    @BeforeEach
    void setUp() {
        s3Client = mock(S3Client.class);
        config = new S3BlobStoreConfig("test-bucket", "eu-central-1", "AKID", "SECRET", null, "prefix/", true);
        store = new S3BlobStore("s3-test", s3Client, config, Long.MAX_VALUE, new TemporaryFiles(temporaryDirectory));
        when(s3Client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(ListMultipartUploadsResponse.builder().build());
    }

    @Test
    void nameAndTypeAreCorrect() {
        assertEquals("s3-test", store.getName());
        assertEquals(BlobStoreType.S3, store.getType());
    }

    @Test
    void storeUploadsBytesAndProperties() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        byte[] data = "Hello S3!".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = Map.of("Content-Type", "text/plain");

        BlobRef ref = store.store(new ByteArrayInputStream(data), headers);

        assertNotNull(ref);
        assertEquals("s3-test", ref.blobStoreName());
        assertNotNull(ref.blobId());

        // The properties first: the object with the content makes the blob
        ArgumentCaptor<PutObjectRequest> requestCaptor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client, times(2)).putObject(requestCaptor.capture(), any(RequestBody.class));

        List<PutObjectRequest> requests = requestCaptor.getAllValues();
        PutObjectRequest propsRequest = requests.get(0);
        PutObjectRequest bytesRequest = requests.get(1);

        assertEquals("test-bucket", bytesRequest.bucket());
        assertTrue(bytesRequest.key().startsWith("prefix/"));
        assertTrue(bytesRequest.key().endsWith(".bytes"));
        assertEquals("text/plain", bytesRequest.contentType());

        assertEquals("test-bucket", propsRequest.bucket());
        assertTrue(propsRequest.key().endsWith(".properties"));
        assertEquals("application/json", propsRequest.contentType());
    }

    @Test
    void getReturnsBlob() throws Exception {
        // Prepare a properties JSON for mock response
        String propsJson = """
                {
                  "size": 9,
                  "contentType": "text/plain",
                  "checksums": {"md5": "abc123"},
                  "createdAt": "2026-01-01T00:00:00Z",
                  "headers": {"Content-Type": "text/plain"}
                }
                """;
        byte[] blobData = "Hello S3!".getBytes(StandardCharsets.UTF_8);

        // Mock properties response
        ResponseInputStream<GetObjectResponse> propsResponse = new ResponseInputStream<>(
                GetObjectResponse.builder().build(),
                AbortableInputStream.create(new ByteArrayInputStream(propsJson.getBytes(StandardCharsets.UTF_8))));

        // Mock bytes response
        ResponseInputStream<GetObjectResponse> bytesResponse = new ResponseInputStream<>(
                GetObjectResponse.builder().build(),
                AbortableInputStream.create(new ByteArrayInputStream(blobData)));

        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenReturn(propsResponse)
                .thenReturn(bytesResponse);

        BlobRef ref = new BlobRef("s3-test", "test-uuid");
        Optional<Blob> result = store.get(ref);

        assertTrue(result.isPresent());
        try (Blob blob = result.get()) {
            assertArrayEquals(blobData, blob.inputStream().readAllBytes());
            assertEquals("text/plain", blob.properties().contentType());
            assertEquals(9, blob.properties().size());
        }

        // Verify two getObject calls: properties first, then bytes
        verify(s3Client, times(2)).getObject(any(GetObjectRequest.class));
    }

    @Test
    void getReturnsEmptyWhenKeyNotFound() {
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Not found").build());

        BlobRef ref = new BlobRef("s3-test", "nonexistent");
        Optional<Blob> result = store.get(ref);

        assertFalse(result.isPresent());
    }

    @Test
    void deleteRemovesBothObjects() {
        // exists() check succeeds
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().build());

        BlobRef ref = new BlobRef("s3-test", "test-uuid");
        boolean result = store.delete(ref);

        assertTrue(result);

        ArgumentCaptor<DeleteObjectRequest> captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client, times(2)).deleteObject(captor.capture());

        List<DeleteObjectRequest> requests = captor.getAllValues();
        assertTrue(requests.get(0).key().endsWith(".bytes"));
        assertTrue(requests.get(1).key().endsWith(".properties"));
        assertEquals("test-bucket", requests.get(0).bucket());
    }

    @Test
    void deleteReturnsFalseWhenBlobDoesNotExist() {
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Not found").build());

        BlobRef ref = new BlobRef("s3-test", "nonexistent");
        boolean result = store.delete(ref);

        assertFalse(result);
        // An earlier attempt may have deleted the content and not the properties.
        verify(s3Client, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void existsReturnsTrueWhenHeadSucceeds() {
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().build());

        BlobRef ref = new BlobRef("s3-test", "test-uuid");
        assertTrue(store.exists(ref));

        ArgumentCaptor<HeadObjectRequest> captor = ArgumentCaptor.forClass(HeadObjectRequest.class);
        verify(s3Client).headObject(captor.capture());
        assertEquals("test-bucket", captor.getValue().bucket());
        assertEquals("prefix/test-uuid.bytes", captor.getValue().key());
    }

    @Test
    void existsReturnsFalseOnNoSuchKey() {
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Not found").build());

        BlobRef ref = new BlobRef("s3-test", "test-uuid");
        assertFalse(store.exists(ref));
    }

    @Test
    void visitGoesThroughAllPages_andTellsBlobsFromOtherObjects() {
        String uuid1 = "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        String uuid2 = "1b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        String uuid3 = "2b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder()
                        .contents(object(uuid1 + ".bytes", 100), object(uuid1 + ".properties", 50),
                                object(uuid2 + ".bytes", 200))
                        .isTruncated(true)
                        .nextContinuationToken("token123")
                        .build())
                .thenReturn(ListObjectsV2Response.builder()
                        .contents(object(uuid2 + ".properties", 50), object(uuid3 + ".properties", 50),
                                object("installations/one", 0), object("other-store/" + uuid1 + ".bytes", 7),
                                object("report.pdf", 7))
                        .isTruncated(false)
                        .build());
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        BlobStoreVisitor visitor = mock(BlobStoreVisitor.class);
        when(visitor.remains(uuid3 + ".properties", 50, WRITTEN)).thenReturn(true);

        store.visit(visitor);

        verify(visitor).blob(uuid1, 100, WRITTEN);
        verify(visitor).blob(uuid2, 200, WRITTEN);
        verify(visitor).remains(uuid3 + ".properties", 50, WRITTEN);
        verify(visitor).foreign("other-store/" + uuid1 + ".bytes", 7);
        verify(visitor).foreign("report.pdf", 7);
        verifyNoMoreInteractions(visitor);
        var deleted = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client).deleteObject(deleted.capture());
        assertEquals("test-bucket", deleted.getValue().bucket());
        assertEquals("prefix/" + uuid3 + ".properties", deleted.getValue().key());
    }

    @Test
    void everyInstallationLeavesANote() {
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder().contents(object("installations/one", 0)).build())
                .thenReturn(ListObjectsV2Response.builder()
                        .contents(object("installations/one", 0), object("installations/two", 0)).build());

        assertEquals(Set.of("one", "two"), store.register("two"));

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertEquals("prefix/installations/two", request.getValue().key());
    }

    /** Whether the content has arrived is unknown then, and nobody would ever ask for it. */
    @Test
    void uploadThatFails_isTakenBack() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build())
                .thenThrow(SdkClientException.create("timeout"));

        assertThrows(MegaRepoException.class, () -> store.store(new ByteArrayInputStream(new byte[1]), Map.of()));

        verify(s3Client, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    private static final Instant WRITTEN = Instant.parse("2026-12-01T00:00:00Z");

    private static S3Object object(String name, long size) {
        return S3Object.builder().key("prefix/" + name).size(size).lastModified(WRITTEN).build();
    }

    @Test
    void storeDefaultsContentTypeToOctetStream() {
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        byte[] data = "binary data".getBytes(StandardCharsets.UTF_8);
        store.store(new ByteArrayInputStream(data), Map.of());

        ArgumentCaptor<PutObjectRequest> captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client, times(2)).putObject(captor.capture(), any(RequestBody.class));

        PutObjectRequest bytesRequest = captor.getAllValues().get(1);
        assertEquals("application/octet-stream", bytesRequest.contentType());
    }

    /** Larger than the heap of the test JVM (512 MB, the Gradle default), so it cannot be collected in memory. */
    @Test
    void storeStreamsObjectsLargerThanTheHeap() {
        long size = 600L * 1024 * 1024;
        List<Long> uploadedLengths = new ArrayList<>();
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
            uploadedLengths.add(invocation.getArgument(1, RequestBody.class).optionalContentLength().orElseThrow());
            return PutObjectResponse.builder().build();
        });

        store.store(new ZeroStream(size), Map.of());

        assertEquals(size, uploadedLengths.get(1));
    }

    @Test
    void storeUploadsWhatItRead_andRemovesTheTemporaryFile() throws IOException {
        byte[] data = "Hello S3!".getBytes(StandardCharsets.UTF_8);
        List<byte[]> uploaded = new ArrayList<>();
        when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
            try (InputStream body = invocation.getArgument(1, RequestBody.class).contentStreamProvider().newStream()) {
                uploaded.add(body.readAllBytes());
            }
            return PutObjectResponse.builder().build();
        });

        store.store(new ByteArrayInputStream(data), Map.of());

        assertArrayEquals(data, uploaded.get(1));
        assertEquals(List.of(), spoolFiles());
    }

    @Test
    void transferThatBreaksOff_neverReachesTheBucket() throws IOException {
        InputStream broken = new SequenceInputStream(new ByteArrayInputStream(new byte[1000]), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset");
            }
        });

        assertThrows(MegaRepoException.class, () -> store.store(broken, Map.of()));

        verify(s3Client, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        assertEquals(List.of(), spoolFiles());
    }

    @Test
    void closingBeforeTheEnd_dropsTheConnection_insteadOfReadingTheRest() throws IOException {
        var aborted = new AtomicBoolean();
        InputStream blob = openBlob(aborted);
        assertEquals('H', blob.read());

        blob.close();

        assertTrue(aborted.get());
    }

    @Test
    void closingAtTheEnd_keepsTheConnection() throws IOException {
        var aborted = new AtomicBoolean();
        InputStream blob = openBlob(aborted);
        blob.readAllBytes();

        blob.close();

        assertFalse(aborted.get());
    }

    private InputStream openBlob(AtomicBoolean aborted) {
        String properties = """
                {"size": 9, "contentType": "text/plain", "checksums": {}, "createdAt": "2026-01-01T00:00:00Z",
                 "headers": {}}
                """;
        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(), AbortableInputStream.create(
                        new ByteArrayInputStream(properties.getBytes(StandardCharsets.UTF_8)))))
                .thenReturn(new ResponseInputStream<>(GetObjectResponse.builder().build(), AbortableInputStream.create(
                        new ByteArrayInputStream("Hello S3!".getBytes(StandardCharsets.UTF_8)),
                        () -> aborted.set(true))));
        return store.get(new BlobRef("s3-test", "blob")).orElseThrow().inputStream();
    }

    private List<Path> spoolFiles() throws IOException {
        try (Stream<Path> files = Files.walk(temporaryDirectory)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".tmp")).toList();
        }
    }

    /** {@code size} zero bytes, without holding any of them. */
    private static final class ZeroStream extends InputStream {
        private long remaining;

        ZeroStream(long size) {
            this.remaining = size;
        }

        @Override
        public int read() {
            return remaining-- > 0 ? 0 : -1;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (remaining <= 0) {
                return -1;
            }
            int count = (int) Math.min(length, remaining);
            remaining -= count;
            return count;
        }
    }
}
