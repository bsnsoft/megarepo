package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ServiceClientConfiguration;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsResponse;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Objects of more than ten bytes are uploaded in parts here. */
class S3MultipartUploadTest {

    private static final long GIGABYTE = 1024L * 1024 * 1024;
    private static final Instant BEGUN = Instant.parse("2026-12-01T00:00:00Z");
    private static final String UUID = "0b0e7c5a-3f1c-4a53-9d2b-0a9b7d1f4c11";

    private final S3Client s3Client = mock(S3Client.class);
    private S3BlobStore store;

    private final List<byte[]> received = new ArrayList<>();

    @BeforeEach
    void server(@TempDir Path temporaryDirectory) {
        store = new S3BlobStore("s3-test", s3Client,
                new S3BlobStoreConfig("test-bucket", "eu-central-1", "AKID", "SECRET", null, "prefix/", true), 10,
                new TemporaryFiles(temporaryDirectory));
        when(s3Client.serviceClientConfiguration()).thenReturn(S3ServiceClientConfiguration.builder().build());
        when(s3Client.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
                .thenReturn(CreateMultipartUploadResponse.builder().uploadId("upload-1").build());
        when(s3Client.uploadPart(any(UploadPartRequest.class), any(RequestBody.class))).thenAnswer(call -> {
            RequestBody body = call.getArgument(1);
            try (InputStream content = body.contentStreamProvider().newStream()) {
                content.read();
            }
            // As if the connection had broken: the client sends the part from its beginning again.
            byte[] part;
            try (InputStream content = body.contentStreamProvider().newStream()) {
                part = content.readAllBytes();
            }
            assertEquals(body.optionalContentLength().orElseThrow(), part.length);
            received.add(part);
            int number = call.getArgument(0, UploadPartRequest.class).partNumber();
            return UploadPartResponse.builder().eTag("etag-" + number).checksumCRC32("crc-" + number).build();
        });
        when(s3Client.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenReturn(CompleteMultipartUploadResponse.builder().build());
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenAnswer(call -> HeadObjectResponse.builder()
                .contentLength(received.stream().mapToLong(part -> part.length).sum()).build());
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder().build());
    }

    @Test
    @DisplayName("a large object is sent in parts, and completed with all of them")
    void upload() throws IOException {
        byte[] content = bytes(34);

        String id = store.write(BlobContent.of(content), "application/zip").ref().blobId();

        assertEquals(List.of(10, 10, 10, 4), received.stream().map(part -> part.length).toList());
        assertArrayEquals(content, join(received));
        ArgumentCaptor<CompleteMultipartUploadRequest> complete =
                ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
        ArgumentCaptor<CreateMultipartUploadRequest> create =
                ArgumentCaptor.forClass(CreateMultipartUploadRequest.class);
        InOrder order = inOrder(s3Client);
        order.verify(s3Client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        order.verify(s3Client).createMultipartUpload(create.capture());
        order.verify(s3Client).completeMultipartUpload(complete.capture());
        assertEquals("prefix/" + id + ".bytes", create.getValue().key());
        assertEquals("application/zip", create.getValue().contentType());
        assertEquals("upload-1", complete.getValue().uploadId());
        assertEquals(34, complete.getValue().mpuObjectSize());
        List<CompletedPart> parts = complete.getValue().multipartUpload().parts();
        assertEquals(List.of(1, 2, 3, 4), parts.stream().map(CompletedPart::partNumber).toList());
        assertEquals("etag-4", parts.getLast().eTag());
        assertEquals("crc-4", parts.getLast().checksumCRC32());
        verify(s3Client, never()).abortMultipartUpload(any(AbortMultipartUploadRequest.class));
        verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    @DisplayName("a small one is still sent in a single request")
    void smallObject() {
        store.write(BlobContent.of(bytes(10)), "text/plain");

        verify(s3Client, never()).createMultipartUpload(any(CreateMultipartUploadRequest.class));
    }

    @Test
    @DisplayName("if a part fails, the others are removed, and there is no object")
    void failingPart() {
        when(s3Client.uploadPart(any(UploadPartRequest.class), any(RequestBody.class)))
                .thenReturn(UploadPartResponse.builder().eTag("etag-1").build())
                .thenThrow(SdkClientException.create("connection reset"));

        assertThrows(MegaRepoException.class, () -> store.write(BlobContent.of(bytes(34)), "text/plain"));

        assertAborted();
        verify(s3Client, never()).completeMultipartUpload(any(CompleteMultipartUploadRequest.class));
        verifyBothObjectsDeleted();
    }

    /** The server may have completed it all the same, and nobody would ever ask for the object. */
    @Test
    @DisplayName("if the answer to the last request gets lost, nothing is left either")
    void lostAnswer() {
        when(s3Client.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
                .thenThrow(SdkClientException.create("timeout"));
        when(s3Client.abortMultipartUpload(any(AbortMultipartUploadRequest.class)))
                .thenThrow(NoSuchUploadException.builder().build());

        assertThrows(MegaRepoException.class, () -> store.write(BlobContent.of(bytes(34)), "text/plain"));

        assertAborted();
        verifyBothObjectsDeleted();
    }

    @Test
    @DisplayName("an object of another size than what was sent is not accepted")
    void incompleteObject() {
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(30L).build());

        MegaRepoException e = assertThrows(
                MegaRepoException.class, () -> store.write(BlobContent.of(bytes(34)), "text/plain"));

        assertTrue(e.getMessage().contains("30 of 34 bytes"), e.getMessage());
        verifyBothObjectsDeleted();
    }

    @ParameterizedTest
    @ValueSource(longs = {
            MultipartUploads.PART_SIZE + 1, 5 * GIGABYTE + 1, 1000 * GIGABYTE, 5 * 1024 * GIGABYTE, 48_828 * GIGABYTE})
    @DisplayName("no more than 10,000 parts of 5 MB to 5 GB each, which is what S3 takes")
    void limitsOfS3(long size) {
        long partSize = new MultipartUploads(s3Client, "b", MultipartUploads.PART_SIZE).partSize(size);

        assertTrue(partSize >= 5 * 1024 * 1024 && partSize <= 5 * GIGABYTE, "part size " + partSize);
        assertTrue(Math.ceilDiv(size, partSize) <= 10_000);
    }

    // ---- What is left if the process dies ----

    @Test
    @DisplayName("the check of the blob store finds unfinished uploads, and removes those it is told to")
    void unfinishedUploads() {
        when(s3Client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(ListMultipartUploadsResponse.builder()
                        .uploads(unfinished(UUID + ".bytes", "old"), unfinished("other/" + UUID + ".bytes", "x"))
                        .isTruncated(true).nextKeyMarker("k").nextUploadIdMarker("u").build())
                .thenReturn(ListMultipartUploadsResponse.builder()
                        .uploads(unfinished("backup.tar", "y"), unfinished(UUID + ".bytes", "running")).build());
        when(s3Client.listParts(any(ListPartsRequest.class))).thenAnswer(call ->
                switch (call.getArgument(0, ListPartsRequest.class).uploadId()) {
                    case "old" -> ListPartsResponse.builder().parts(part(10, 5), part(7, 60)).build();
                    case "running" -> ListPartsResponse.builder().build();
                    default -> ListPartsResponse.builder().parts(part(1, 1)).build();
                });
        BlobStoreVisitor visitor = mock(BlobStoreVisitor.class);
        when(visitor.remains(UUID + ".bytes", 17, BEGUN.plusSeconds(60))).thenReturn(true);

        store.visit(visitor);

        verify(visitor).remains(UUID + ".bytes", 17, BEGUN.plusSeconds(60));
        verify(visitor).remains(UUID + ".bytes", 0, BEGUN);
        verifyNoMoreInteractions(visitor);
        ArgumentCaptor<AbortMultipartUploadRequest> aborted =
                ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);
        verify(s3Client).abortMultipartUpload(aborted.capture());
        assertEquals("old", aborted.getValue().uploadId());
        assertEquals("prefix/" + UUID + ".bytes", aborted.getValue().key());
    }

    @Test
    @DisplayName("an upload that ends while it is looked at is no error")
    void endedMeanwhile() {
        when(s3Client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenReturn(ListMultipartUploadsResponse.builder()
                        .uploads(unfinished(UUID + ".bytes", "done")).build());
        when(s3Client.listParts(any(ListPartsRequest.class))).thenThrow(NoSuchUploadException.builder().build());
        BlobStoreVisitor visitor = mock(BlobStoreVisitor.class);

        store.visit(visitor);

        verify(visitor, never()).remains(any(), anyLong(), any());
    }

    /** The account needs another permission for it than for everything else. */
    @Test
    @DisplayName("a bucket that does not tell about unfinished uploads can be checked all the same")
    void notAllowedToLook() {
        when(s3Client.listMultipartUploads(any(ListMultipartUploadsRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(403).message("Access Denied").build());
        BlobStoreVisitor visitor = mock(BlobStoreVisitor.class);

        store.visit(visitor);

        verifyNoMoreInteractions(visitor);
    }

    // ---- Helpers ----

    private void assertAborted() {
        ArgumentCaptor<AbortMultipartUploadRequest> aborted =
                ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);
        verify(s3Client).abortMultipartUpload(aborted.capture());
        assertEquals("upload-1", aborted.getValue().uploadId());
    }

    private void verifyBothObjectsDeleted() {
        ArgumentCaptor<DeleteObjectRequest> deleted = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3Client, times(2)).deleteObject(deleted.capture());
        assertTrue(deleted.getAllValues().get(0).key().endsWith(".bytes"));
        assertTrue(deleted.getAllValues().get(1).key().endsWith(".properties"));
    }

    private static MultipartUpload unfinished(String name, String uploadId) {
        return MultipartUpload.builder().key("prefix/" + name).uploadId(uploadId).initiated(BEGUN).build();
    }

    private static Part part(long size, long secondsLater) {
        return Part.builder().size(size).lastModified(BEGUN.plusSeconds(secondsLater)).build();
    }

    private static byte[] bytes(int length) {
        byte[] bytes = new byte[length];
        IntStream.range(0, length).forEach(i -> bytes[i] = (byte) i);
        return bytes;
    }

    private static byte[] join(List<byte[]> parts) throws IOException {
        var joined = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            joined.write(part);
        }
        return joined.toByteArray();
    }
}
