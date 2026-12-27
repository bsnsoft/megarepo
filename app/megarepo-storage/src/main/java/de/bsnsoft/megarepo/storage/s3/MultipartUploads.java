package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.exception.MegaRepoException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListPartsRequest;
import software.amazon.awssdk.services.s3.model.MultipartUpload;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;
import software.amazon.awssdk.services.s3.paginators.ListMultipartUploadsIterable;
import software.amazon.awssdk.services.s3.paginators.ListPartsIterable;

import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads large objects in parts, because S3 takes no more than 5 GB in one request. A part that
 * fails is sent again on its own, so this is used for much smaller objects already.
 *
 * <p>Nobody can see an object before all of its parts are there and the upload is completed. So an
 * object is as complete as one that was sent in a single request, however the upload ends. What an
 * upload can leave behind are parts: they are in no listing of objects, and still take space.
 */
final class MultipartUploads {

    private static final Logger log = LoggerFactory.getLogger(MultipartUploads.class);

    static final long PART_SIZE = 100L * 1024 * 1024;
    private static final long MAX_PARTS = 10_000;

    private final S3Client s3Client;
    private final String bucket;
    private final long minimumPartSize;

    MultipartUploads(S3Client s3Client, String bucket, long minimumPartSize) {
        this.s3Client = s3Client;
        this.bucket = bucket;
        this.minimumPartSize = minimumPartSize;
    }

    boolean isWorthIt(long size) {
        return size > minimumPartSize;
    }

    /** All parts but the last one have the same size; some of the servers that speak S3 insist on it. */
    long partSize(long size) {
        return Math.max(minimumPartSize, Math.ceilDiv(size, MAX_PARTS));
    }

    void upload(String key, String contentType, Path file, long size) throws IOException {
        String uploadId = s3Client.createMultipartUpload(CreateMultipartUploadRequest.builder()
                .bucket(bucket).key(key).contentType(contentType).checksumAlgorithm(checksumOfParts())
                .build()).uploadId();
        boolean completed = false;
        try {
            List<CompletedPart> parts = new ArrayList<>();
            long partSize = partSize(size);
            for (long offset = 0; offset < size; offset += partSize) {
                parts.add(uploadPart(
                        key, uploadId, parts.size() + 1, file, offset, Math.min(partSize, size - offset)));
            }
            s3Client.completeMultipartUpload(CompleteMultipartUploadRequest.builder()
                    .bucket(bucket).key(key).uploadId(uploadId)
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build())
                    .mpuObjectSize(size)
                    .build());
            completed = true;
        } finally {
            if (!completed) {
                abortQuietly(key, uploadId);
            }
        }
        // S3 refuses to complete an upload of another size. Not every server that speaks S3 looks.
        long stored = s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
                .contentLength();
        if (stored != size) {
            throw new MegaRepoException("S3 has stored %d of %d bytes of %s".formatted(stored, size, key));
        }
    }

    /**
     * The checksum the client adds to every part, or {@code null}. It does not announce it on its
     * own, and S3 refuses parts with a checksum it has not been told of. An administrator can switch
     * the checksums off, for servers that do not know them.
     */
    private ChecksumAlgorithm checksumOfParts() {
        return s3Client.serviceClientConfiguration().requestChecksumCalculation()
                == RequestChecksumCalculation.WHEN_SUPPORTED ? ChecksumAlgorithm.CRC32 : null;
    }

    private CompletedPart uploadPart(String key, String uploadId, int number, Path file, long offset, long length)
            throws IOException {
        try (var content = new FilePart(file, offset, length)) {
            UploadPartResponse part = s3Client.uploadPart(
                    UploadPartRequest.builder()
                            .bucket(bucket).key(key).uploadId(uploadId).partNumber(number).contentLength(length)
                            .build(),
                    RequestBody.fromContentProvider(content, length, "application/octet-stream"));
            // The checksum the client has sent with the part. S3 wants to have it confirmed.
            return CompletedPart.builder()
                    .partNumber(number)
                    .eTag(part.eTag())
                    .checksumCRC32(part.checksumCRC32())
                    .checksumCRC32C(part.checksumCRC32C())
                    .checksumCRC64NVME(part.checksumCRC64NVME())
                    .checksumSHA1(part.checksumSHA1())
                    .checksumSHA256(part.checksumSHA256())
                    .build();
        }
    }

    private void abort(String key, String uploadId) {
        s3Client.abortMultipartUpload(AbortMultipartUploadRequest.builder()
                .bucket(bucket).key(key).uploadId(uploadId).build());
    }

    private void abortQuietly(String key, String uploadId) {
        try {
            abort(key, uploadId);
        } catch (NoSuchUploadException e) {
            // It was completed, and only the answer got lost.
        } catch (SdkException e) {
            log.warn("The parts of {} that have been uploaded stay in the bucket '{}' until the task 'Check blob "
                    + "stores' removes them: {}", key, bucket, e.getMessage());
        }
    }

    // ---- What is left of uploads nobody has ended ----

    /** Decides about an unfinished upload. */
    interface Unfinished {

        /**
         * @param size        what has been uploaded of it
         * @param lastWritten when the last part arrived
         * @return whether to remove it
         */
        boolean remove(String key, long size, Instant lastWritten);
    }

    /** Goes through the uploads that have been begun and not ended, whoever has begun them. */
    void forEachUnfinished(String prefix, Unfinished decision) {
        try {
            var uploads = new ListMultipartUploadsIterable(
                    s3Client, ListMultipartUploadsRequest.builder().bucket(bucket).prefix(prefix).build()).uploads();
            // Not while the list is being read, which continues where the last page has ended.
            for (MultipartUpload upload : uploads.stream().toList()) {
                removeIfWanted(upload, decision);
            }
        } catch (SdkException e) {
            // Everything else in the bucket can still be checked.
            log.warn("Cannot look for unfinished uploads in the bucket '{}'. If there are any, they take space: {}",
                    bucket, e.getMessage());
        }
    }

    private void removeIfWanted(MultipartUpload upload, Unfinished decision) {
        long size = 0;
        Instant lastWritten = upload.initiated();
        try {
            for (Part part : new ListPartsIterable(s3Client, ListPartsRequest.builder()
                    .bucket(bucket).key(upload.key()).uploadId(upload.uploadId()).build()).parts()) {
                size += part.size();
                if (part.lastModified().isAfter(lastWritten)) {
                    lastWritten = part.lastModified();
                }
            }
            if (decision.remove(upload.key(), size, lastWritten)) {
                abort(upload.key(), upload.uploadId());
            }
        } catch (NoSuchUploadException e) {
            // It has ended meanwhile.
        }
    }

    // ---- Content ----

    /** A section of a file, from the beginning again if the client has to send it once more. */
    private static final class FilePart implements ContentStreamProvider, Closeable {

        private final Path file;
        private final long offset;
        private final long length;
        private InputStream current;

        FilePart(Path file, long offset, long length) {
            this.file = file;
            this.offset = offset;
            this.length = length;
        }

        @Override
        public InputStream newStream() {
            try {
                close();
                SeekableByteChannel channel = Files.newByteChannel(file);
                current = new Section(Channels.newInputStream(channel), length);
                channel.position(offset);
                return current;
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read the temporary file of an upload", e);
            }
        }

        @Override
        public void close() throws IOException {
            if (current != null) {
                current.close();
            }
        }
    }

    /** The first bytes of a stream. */
    private static final class Section extends FilterInputStream {

        private long remaining;

        Section(InputStream in, long length) {
            super(in);
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining == 0) {
                return -1;
            }
            int count = super.read(buffer, offset, (int) Math.min(length, remaining));
            remaining -= Math.max(count, 0);
            return count;
        }

        @Override
        public long skip(long count) throws IOException {
            long skipped = super.skip(Math.min(count, remaining));
            remaining -= skipped;
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }

        @Override
        public boolean markSupported() {
            return false;
        }
    }
}
