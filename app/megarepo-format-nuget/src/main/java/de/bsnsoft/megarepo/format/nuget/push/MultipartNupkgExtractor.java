package de.bsnsoft.megarepo.format.nuget.push;

import org.springframework.stereotype.Component;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Extracts the package from a {@code dotnet nuget push} request body.
 *
 * <p>The NuGet client sends {@code PUT multipart/form-data} with a single
 * file part. Servlet-container multipart parsing ({@code request.getParts()})
 * is unreliable for non-POST methods across containers, so this is a small,
 * deterministic boundary parser for exactly that shape. Non-multipart bodies
 * (e.g. {@code curl --upload-file}) are passed through unchanged.
 *
 * <p>The package is streamed. Only the part headers have to fit into the buffer.
 */
@Component
public class MultipartNupkgExtractor {

    private static final byte[] CRLF_CRLF = {'\r', '\n', '\r', '\n'};
    private static final int BUFFER_SIZE = 64 * 1024;

    /**
     * @param contentType the request {@code Content-Type} header (may be null)
     * @param body        the full request body
     * @return the content of the first multipart part, or the body itself when
     *         the request is not multipart; empty when there is no body or a
     *         multipart body contains no part. Reading the content fails with an
     *         {@link EOFException} if the body ends before the part does
     */
    public Optional<InputStream> extract(String contentType, InputStream body) throws IOException {
        String boundary = boundaryOf(contentType);
        if (boundary == null) {
            var peekable = new PushbackInputStream(body);
            int first = peekable.read();
            if (first < 0) {
                return Optional.empty();
            }
            peekable.unread(first);
            return Optional.of(peekable);
        }

        byte[] buffer = new byte[BUFFER_SIZE];
        int length = body.readNBytes(buffer, 0, buffer.length);
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        int partStart = indexOf(buffer, length, delimiter, 0);
        int headersEnd = partStart < 0 ? -1 : indexOf(buffer, length, CRLF_CRLF, partStart + delimiter.length);
        if (headersEnd < 0) {
            return Optional.empty();
        }
        // Content ends at CRLF + next delimiter
        byte[] closing = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        return Optional.of(new PartContent(body, buffer, headersEnd + CRLF_CRLF.length, length, closing));
    }

    private static String boundaryOf(String contentType) {
        if (contentType == null) {
            return null;
        }
        String lower = contentType.toLowerCase();
        if (!lower.startsWith("multipart/")) {
            return null;
        }
        for (String param : contentType.split(";")) {
            String trimmed = param.trim();
            if (trimmed.toLowerCase().startsWith("boundary=")) {
                String value = trimmed.substring("boundary=".length()).trim();
                if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
                    value = value.substring(1, value.length() - 1);
                }
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    /** Searches the first {@code length} bytes of the haystack. */
    private static int indexOf(byte[] haystack, int length, byte[] needle, int from) {
        outer:
        for (int i = Math.max(from, 0); i <= length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** Everything up to the closing delimiter, which can lie across two reads. */
    private static final class PartContent extends InputStream {

        private final InputStream body;
        private final byte[] buffer;
        private final byte[] closing;
        private int start;
        private int end;
        /** How many bytes from {@code start} on are certain to be content. */
        private int content;
        private boolean closed;

        PartContent(InputStream body, byte[] buffer, int start, int end, byte[] closing) {
            this.body = body;
            this.buffer = buffer;
            this.start = start;
            this.end = end;
            this.closing = closing;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            if (content == 0 && !closed) {
                findContent();
            }
            if (content == 0) {
                return -1;
            }
            int count = Math.min(length, content);
            System.arraycopy(buffer, start, target, offset, count);
            start += count;
            content -= count;
            return count;
        }

        private void findContent() throws IOException {
            System.arraycopy(buffer, start, buffer, 0, end - start);
            end -= start;
            start = 0;
            while (true) {
                int delimiter = indexOf(buffer, end, closing, 0);
                if (delimiter >= 0) {
                    content = delimiter;
                    closed = true;
                    return;
                }
                if (end >= closing.length) {
                    // The last bytes may be the beginning of the delimiter.
                    content = end - closing.length + 1;
                    return;
                }
                int count = body.read(buffer, end, buffer.length - end);
                if (count < 0) {
                    throw new EOFException("The multipart body ends before its closing boundary");
                }
                end += count;
            }
        }
    }
}
