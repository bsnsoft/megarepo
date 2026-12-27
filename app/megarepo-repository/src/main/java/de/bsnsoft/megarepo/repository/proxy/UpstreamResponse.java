package de.bsnsoft.megarepo.repository.proxy;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The answer of an upstream, its body not read yet. Close it: that gives the connection back.
 * Closing the body is the same thing.
 */
public final class UpstreamResponse implements Closeable {

    private final int status;
    private final URI uri;
    private final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final InputStream body;

    /**
     * @param uri  where the answer came from, after redirects
     * @param body empty rather than {@code null} if there is none
     */
    public UpstreamResponse(int status, URI uri, Map<String, List<String>> headers, InputStream body) {
        this.status = status;
        this.uri = uri;
        this.headers.putAll(headers);
        this.body = body == null ? InputStream.nullInputStream() : body;
    }

    public int status() {
        return status;
    }

    public URI uri() {
        return uri;
    }

    public Optional<String> header(String name) {
        return headers(name).stream().findFirst();
    }

    public List<String> headers(String name) {
        return headers.getOrDefault(name, List.of());
    }

    /** What {@code Content-Length} says, or -1. */
    public long contentLength() {
        try {
            return header("Content-Length").map(String::trim).map(Long::parseLong).orElse(-1L);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public InputStream body() {
        return body;
    }

    /** Reads the whole body as UTF-8, which is what JSON is written in, and closes the response. */
    public String text() throws IOException {
        try (body) {
            return new String(body.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public void close() throws IOException {
        body.close();
    }
}
