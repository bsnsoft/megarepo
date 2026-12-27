package de.bsnsoft.megarepo.repository.advisory.ghsa;

import de.bsnsoft.megarepo.repository.proxy.UpstreamHttp;
import de.bsnsoft.megarepo.repository.proxy.UpstreamRequest;
import de.bsnsoft.megarepo.repository.proxy.UpstreamResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An HTTP client that answers from a queue of canned responses and records the
 * requests it was given. No socket is ever opened — every GHSA test in this package runs
 * without network access, which is the point: a test that depends on api.github.com is a
 * test that fails on an air-gapped customer's CI.
 */
class StubHttpClient implements UpstreamHttp {

    private record Canned(int statusCode, String body, Map<String, String> headers) {}

    private final Deque<Object> responses = new ArrayDeque<>();
    private final List<UpstreamRequest> requests = new ArrayList<>();

    /** Queues a response; the queue is consumed in order, one entry per request. */
    StubHttpClient respond(int statusCode, String body, Map<String, String> headers) {
        responses.add(new Canned(statusCode, body, headers));
        return this;
    }

    StubHttpClient respond(int statusCode, String body) {
        return respond(statusCode, body, Map.of());
    }

    /** Queues a connection failure. */
    StubHttpClient fail(IOException failure) {
        responses.add(failure);
        return this;
    }

    List<UpstreamRequest> requests() {
        return List.copyOf(requests);
    }

    UpstreamRequest lastRequest() {
        if (requests.isEmpty()) {
            throw new IllegalStateException("No request was made");
        }
        return requests.get(requests.size() - 1);
    }

    @Override
    public UpstreamResponse send(UpstreamRequest request) throws IOException {
        requests.add(request);
        Object next = responses.poll();
        if (next == null) {
            throw new IllegalStateException("Unexpected request, no response queued: " + request.uri());
        }
        if (next instanceof IOException failure) {
            throw failure;
        }
        Canned canned = (Canned) next;
        Map<String, List<String>> headers = new HashMap<>();
        canned.headers().forEach((name, value) -> headers.put(name, List.of(value)));
        return new UpstreamResponse(
                canned.statusCode(),
                request.uri(),
                headers,
                canned.body() == null ? null : new ByteArrayInputStream(canned.body().getBytes(StandardCharsets.UTF_8)));
    }
}
