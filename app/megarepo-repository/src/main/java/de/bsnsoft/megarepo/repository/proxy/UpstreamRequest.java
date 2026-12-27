package de.bsnsoft.megarepo.repository.proxy;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;

/**
 * A request to an upstream.
 *
 * @param method    {@code GET} or {@code HEAD}
 * @param headers   an {@code Authorization} header is for the server in {@code uri} and is not
 *                  sent to any other, wherever that server redirects to
 * @param timeout   how long the answer may take to start, connecting included. The body has the
 *                  read timeout of the client, for each read
 * @param httpProxy the forward proxy for this request, {@code null} for the one of the instance
 */
public record UpstreamRequest(
        String method,
        URI uri,
        Map<String, String> headers,
        Duration timeout,
        RemoteHttpClient.HttpProxyConfig httpProxy) {

    public UpstreamRequest {
        var ignoringCase = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        if (headers != null) {
            ignoringCase.putAll(headers);
        }
        headers = ignoringCase;
    }

    public static UpstreamRequest get(URI uri, Map<String, String> headers, Duration timeout) {
        return new UpstreamRequest("GET", uri, headers, timeout, null);
    }

    /** The same request to another address, with or without the {@code Authorization} header. */
    UpstreamRequest to(URI target, boolean keepLogin) {
        var remaining = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        remaining.putAll(headers);
        if (!keepLogin) {
            remaining.remove("Authorization");
        }
        return new UpstreamRequest(method, target, remaining, timeout, httpProxy);
    }
}
