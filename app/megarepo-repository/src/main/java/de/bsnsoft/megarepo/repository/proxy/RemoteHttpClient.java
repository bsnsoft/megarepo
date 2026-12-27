package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

@Component
public class RemoteHttpClient {

    private static final Logger log = LoggerFactory.getLogger(RemoteHttpClient.class);

    private final OutboundNetwork network;
    private final UpstreamHttpClient http;
    private final String userAgent;
    private final Duration connectTimeout;
    private final Duration readTimeout;
    private final int retryOnTimeout;

    /** @param outboundProxy applies until {@link #applyRuntimeConfig} is called */
    public RemoteHttpClient(
            @Value("${megarepo.proxy.connect-timeout:5s}") Duration connectTimeout,
            @Value("${megarepo.proxy.read-timeout:30s}") Duration readTimeout,
            @Value("${megarepo.proxy.user-agent:MegaRepo/1.0}") String userAgent,
            @Value("${megarepo.proxy.retry-on-timeout:1}") int retryOnTimeout,
            OutboundProxyProperties outboundProxy,
            OutboundNetwork network) {
        this.network = network;
        this.http = new UpstreamHttpClient(network, connectTimeout, readTimeout);
        this.userAgent = userAgent;
        this.connectTimeout = connectTimeout;
        this.readTimeout = readTimeout;
        this.retryOnTimeout = retryOnTimeout;
        applyRuntimeConfig(outboundProxy);
    }

    /**
     * Makes this the forward proxy of the instance, for every outgoing connection and at once.
     *
     * <p>Called by the runtime configuration layer (UI {@code System → HTTP}) when the
     * persisted proxy settings change, and once at startup once the persisted settings
     * are resolved. When the UI has not been configured, the effective configuration is
     * the deployment-side fallback, so behavior is identical to a fresh boot.
     *
     * <p>Without a proxy the JVM properties ({@code -Dhttp.proxyHost=...} via
     * {@code JAVA_TOOL_OPTIONS}) apply.
     *
     * @param effective the effective outbound-proxy configuration to apply
     */
    public void applyRuntimeConfig(OutboundProxyProperties effective) {
        if (effective == null || !effective.enabled()) {
            network.useProxy(null);
            return;
        }
        if (effective.host() == null || effective.host().isBlank()) {
            throw new IllegalStateException(
                    "megarepo.outbound-proxy.enabled=true but megarepo.outbound-proxy.host is not set");
        }
        network.useProxy(effective.toOutboundProxy());
        log.info(
                "Outbound proxy enabled: {}:{} (auth: {}, non-proxy-hosts: {})",
                effective.host(),
                effective.port(),
                effective.hasAuth() ? "yes" : "no",
                effective.nonProxyHosts());
    }

    public RemoteResponse fetch(String remoteUrl, Map<String, String> extraHeaders) throws IOException {
        return doFetch(remoteUrl, extraHeaders, null);
    }

    /**
     * The client underneath, for callers that need more of the HTTP response than
     * {@link RemoteResponse} carries: the advisory sources read {@code X-RateLimit-*} and
     * {@code Retry-After} headers to pace themselves.
     *
     * <p>Nobody builds an HTTP client of their own. It would silently bypass the outbound proxy,
     * the added certificates and the check of the address, and on a customer network with no
     * direct egress fail in a way that looks like the feed being down.
     */
    public UpstreamHttpClient upstreamHttpClient() {
        return http;
    }

    /**
     * Fetch a remote URL using the given HTTP proxy configuration.
     *
     * @param remoteUrl the URL to fetch
     * @param extraHeaders additional headers to send
     * @param proxyConfig proxy configuration (host, port, optional username/password)
     * @return the remote response
     */
    public RemoteResponse fetchViaProxy(
            String remoteUrl, Map<String, String> extraHeaders, HttpProxyConfig proxyConfig) throws IOException {
        return doFetch(remoteUrl, extraHeaders, proxyConfig);
    }

    public RemoteResponse fetchWithAuth(
            String remoteUrl, String username, String password) throws IOException {
        return fetchWithAuth(remoteUrl, username, password, Map.of());
    }

    public RemoteResponse fetchWithAuth(
            String remoteUrl, String username, String password, Map<String, String> extraHeaders)
            throws IOException {
        return fetch(remoteUrl, withBasicAuth(username, password, extraHeaders));
    }

    /**
     * Fetch with both upstream auth and HTTP proxy.
     */
    public RemoteResponse fetchWithAuthViaProxy(
            String remoteUrl, String username, String password, HttpProxyConfig proxyConfig) throws IOException {
        return fetchWithAuthViaProxy(remoteUrl, username, password, proxyConfig, Map.of());
    }

    public RemoteResponse fetchWithAuthViaProxy(
            String remoteUrl,
            String username,
            String password,
            HttpProxyConfig proxyConfig,
            Map<String, String> extraHeaders)
            throws IOException {
        return fetchViaProxy(remoteUrl, withBasicAuth(username, password, extraHeaders), proxyConfig);
    }

    /**
     * Combines caller-supplied headers with an upstream Basic {@code Authorization} header.
     * The credentials always win, so a format can never accidentally drop upstream auth.
     */
    private static Map<String, String> withBasicAuth(
            String username, String password, Map<String, String> extraHeaders) {
        String credentials = username + ":" + password;
        String encoded = Base64.getEncoder()
                .encodeToString(credentials.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> headers = new java.util.HashMap<>();
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }
        headers.put("Authorization", "Basic " + encoded);
        return headers;
    }

    private RemoteResponse doFetch(
            String remoteUrl, Map<String, String> extraHeaders, HttpProxyConfig proxyConfig) throws IOException {
        log.debug("Fetching remote URL: {}", remoteUrl);

        // A request in a hurry waits less for the answer to start, and only once.
        Optional<Duration> patience = UpstreamPatience.limit().filter(limit -> limit.compareTo(readTimeout) < 0);
        int retries = patience.isPresent() ? 0 : retryOnTimeout;

        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", userAgent);
        // Nobody negotiates compression for us. Asking for gzip and inflating the body here
        // cuts upstream transfer dramatically for text metadata — an npm packument such as
        // @typescript-eslint/parser is ~15 MB raw but ~2.9 MB gzipped (GitHub #1).
        headers.put("Accept-Encoding", "gzip");
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }

        var request = new UpstreamRequest(
                "GET", URI.create(remoteUrl), headers, patience.orElse(readTimeout), proxyConfig);
        HttpTimeoutException lastTimeout = null;

        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                if (attempt > 0) {
                    log.warn(
                            "Retrying remote fetch (attempt {}/{}) after timeout for URL: {}",
                            attempt + 1,
                            retries + 1,
                            remoteUrl);
                }

                UpstreamResponse response = http.send(request);
                long contentLength = response.contentLength();
                InputStream body = new UpstreamBodyStream(response.body(), contentLength, readTimeout);
                // Only a delivered document is worth inflating. Error responses are
                // closed unread, and an empty one marked as gzip would turn a plain
                // 404 into a failed transfer here.
                if (response.status() == 200 && isGzipEncoded(response)) {
                    body = inflate(body);
                    // Content-Length described the compressed payload; it no longer
                    // matches the stream the caller will read.
                    contentLength = -1;
                }

                return new RemoteResponse(
                        response.status(),
                        body,
                        contentLength,
                        response.header("Content-Type").orElse("application/octet-stream"));
            } catch (IOException e) {
                HttpTimeoutException timeout = timeoutBehind(e);
                if (timeout == null) {
                    throw e;
                }
                log.warn("Timeout fetching remote URL (attempt {}/{}): {}", attempt + 1, retries + 1, remoteUrl);
                if (timeout instanceof HttpConnectTimeoutException) {
                    // The operating system has repeated its connection attempts all along.
                    // Another round costs the client the same time again and changes nothing.
                    throw new UpstreamTimeoutException(
                            "No connection within %d ms for URL: %s".formatted(connectTimeout.toMillis(), remoteUrl),
                            timeout);
                }
                if (patience.isPresent()) {
                    throw new UpstreamTooSlowException(
                            "No answer within %d ms for URL: %s".formatted(patience.get().toMillis(), remoteUrl),
                            timeout);
                }
                lastTimeout = timeout;
            }
        }

        // All retries exhausted
        throw new UpstreamTimeoutException(
                "Upstream timeout after %d attempt(s) for URL: %s".formatted(retries + 1, remoteUrl),
                lastTimeout);
    }

    private static HttpTimeoutException timeoutBehind(IOException failure) {
        if (failure instanceof HttpTimeoutException timeout) {
            return timeout;
        }
        return failure.getCause() instanceof HttpTimeoutException timeout ? timeout : null;
    }

    /** Reads the gzip header, so this can fail (or time out) like any other read of the body. */
    private static InputStream inflate(InputStream compressed) throws IOException {
        try {
            return new GZIPInputStream(compressed);
        } catch (IOException e) {
            compressed.close();
            throw e;
        }
    }

    /**
     * Returns {@code true} when the upstream body is gzip-encoded and must be inflated
     * before it reaches the caller. Only {@code gzip} is negotiated (see the request
     * header set in {@link #doFetch}), so no other encoding is expected here.
     */
    private static boolean isGzipEncoded(UpstreamResponse response) {
        return response.header("Content-Encoding")
                .map(encoding -> encoding.trim().equalsIgnoreCase("gzip"))
                .orElse(false);
    }

    public record RemoteResponse(
            int statusCode,
            InputStream body,
            long contentLength,
            String contentType) {}

    /**
     * Configuration for an HTTP proxy used for upstream fetches.
     */
    public record HttpProxyConfig(String host, int port, String username, String password) {

        /** Without the password. */
        @Override
        public String toString() {
            return "HttpProxyConfig[%s:%d]".formatted(host, port);
        }

        /**
         * Creates a proxy config without authentication.
         */
        public HttpProxyConfig(String host, int port) {
            this(host, port, null, null);
        }
    }
}
