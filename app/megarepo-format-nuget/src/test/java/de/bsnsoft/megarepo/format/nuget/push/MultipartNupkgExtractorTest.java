package de.bsnsoft.megarepo.format.nuget.push;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultipartNupkgExtractorTest {

    private final MultipartNupkgExtractor extractor = new MultipartNupkgExtractor();

    @Test
    void extract_singleFilePart_returnsExactBytes() throws IOException {
        byte[] payload = binaryPayload();
        byte[] body = multipartBody("ABC123boundary", payload);

        Optional<byte[]> result = extract(
                "multipart/form-data; boundary=ABC123boundary", body);

        assertTrue(result.isPresent());
        assertArrayEquals(payload, result.get());
    }

    @Test
    void extract_quotedBoundary_works() throws IOException {
        byte[] payload = binaryPayload();
        byte[] body = multipartBody("xYz", payload);

        Optional<byte[]> result = extract(
                "multipart/form-data; boundary=\"xYz\"", body);

        assertTrue(result.isPresent());
        assertArrayEquals(payload, result.get());
    }

    @Test
    void extract_nonMultipart_passesBodyThrough() throws IOException {
        byte[] body = binaryPayload();
        Optional<byte[]> result = extract("application/octet-stream", body);
        assertTrue(result.isPresent());
        assertArrayEquals(body, result.get());
    }

    @Test
    void extract_missingContentType_passesBodyThrough() throws IOException {
        byte[] body = binaryPayload();
        Optional<byte[]> result = extract(null, body);
        assertTrue(result.isPresent());
        assertArrayEquals(body, result.get());
    }

    @Test
    void extract_emptyBody_returnsEmpty() throws IOException {
        assertTrue(extract("multipart/form-data; boundary=x", new byte[0]).isEmpty());
    }

    @Test
    void extract_malformedMultipart_returnsEmpty() throws IOException {
        byte[] body = "--x\r\nno terminating boundary".getBytes(StandardCharsets.ISO_8859_1);
        assertTrue(extract("multipart/form-data; boundary=x", body).isEmpty());
    }

    @Test
    void extract_missingBoundaryAtTheEnd_isAnError() throws IOException {
        byte[] body = multipartBody("x", binaryPayload());
        byte[] truncated = Arrays.copyOf(body, body.length - 10);

        assertThrows(EOFException.class, () -> extract("multipart/form-data; boundary=x", truncated));
    }

    /** Larger than any buffer, and full of what looks like the beginning of the boundary. */
    @Test
    void extract_largePart_isStreamedByteExact() throws IOException {
        byte[] payload = "\r\n--long-boundar\r\r\n--".repeat(20_000).getBytes(StandardCharsets.ISO_8859_1);
        byte[] body = multipartBody("long-boundary", payload);
        var trickling = new FilterInputStream(new ByteArrayInputStream(body)) {
            private int size;

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                size = size % 1500 + 7;
                return super.read(target, offset, Math.min(length, size));
            }
        };

        InputStream part = extractor.extract("multipart/form-data; boundary=long-boundary", trickling).orElseThrow();

        assertArrayEquals(payload, part.readAllBytes());
    }

    private Optional<byte[]> extract(String contentType, byte[] body) throws IOException {
        Optional<InputStream> content = extractor.extract(contentType, new ByteArrayInputStream(body));
        return content.isEmpty() ? Optional.empty() : Optional.of(content.get().readAllBytes());
    }

    /** Binary content with CR/LF and boundary-ish bytes — must survive byte-exact. */
    private static byte[] binaryPayload() {
        byte[] payload = new byte[512];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        return payload;
    }

    private static byte[] multipartBody(String boundary, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"package\"; filename=\"package.nupkg\"\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write(payload);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }
}
