package de.bsnsoft.megarepo.storage.s3;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.HttpHost;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Connects to S3 with the network settings of the instance: the outbound proxy with its
 * exceptions, and the added certificates. Both can change while the blob store is in use.
 *
 * <p>The allowed private networks do not apply. The endpoint is set by an administrator, and
 * nothing that is stored there or comes from there leads to another address.
 */
final class OutboundS3HttpClient implements SdkHttpClient {

    private static final Logger log = LoggerFactory.getLogger(OutboundS3HttpClient.class);

    /** How long downloads that are running when the proxy changes have to finish. */
    private static final Duration GRACE = Duration.ofHours(1);

    /**
     * A download keeps its connection for as long as the client of MegaRepo takes. With the 50 of the
     * SDK, the next one waited for ten seconds and failed. This is more than requests that the web
     * server works on at the same time, so it is that which sets the limit.
     */
    private static final int MAX_CONNECTIONS = 1000;

    private final OutboundNetwork network;
    private final boolean useOutboundProxy;
    private volatile Current current;

    private record Current(Optional<OutboundProxy> proxy, SdkHttpClient client) {}

    /** @param useOutboundProxy {@code false} for what the AWS SDK does by itself */
    OutboundS3HttpClient(OutboundNetwork network, boolean useOutboundProxy) {
        this.network = network;
        this.useOutboundProxy = useOutboundProxy;
        this.current = new Current(proxy(), client(proxy()));
    }

    @Override
    public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
        Current client = current;
        if (!client.proxy().equals(proxy())) {
            client = replace();
        }
        return client.client().prepareRequest(request);
    }

    private synchronized Current replace() {
        Optional<OutboundProxy> proxy = proxy();
        if (!current.proxy().equals(proxy)) {
            SdkHttpClient previous = current.client();
            current = new Current(proxy, client(proxy));
            log.info("S3 connections use {}", proxy.map(OutboundProxy::toString).orElse("no outbound proxy"));
            CompletableFuture.delayedExecutor(GRACE.toMinutes(), TimeUnit.MINUTES).execute(previous::close);
        }
        return current;
    }

    private Optional<OutboundProxy> proxy() {
        return useOutboundProxy ? network.current().proxy() : Optional.empty();
    }

    private SdkHttpClient client(Optional<OutboundProxy> outboundProxy) {
        var builder = Apache5HttpClient.builder()
                .maxConnections(MAX_CONNECTIONS)
                // Asked for every connection, so a new certificate needs no new client.
                .tlsSocketStrategy((socket, host, port, attachment, context) -> new DefaultClientTlsStrategy(
                                network.current().sslContext(), HostnameVerificationPolicy.BUILTIN, null)
                        .upgrade(socket, host, port, attachment, context));
        outboundProxy.ifPresent(proxy -> {
            HttpHost proxyHost = new HttpHost("http", proxy.host(), proxy.port());
            builder.httpRoutePlanner((target, context) -> route(target, proxy, proxyHost));
            if (proxy.hasLogin()) {
                var login = new UsernamePasswordCredentials(proxy.username(), proxy.password().toCharArray());
                builder.credentialsProvider((scope, context) ->
                        proxy.host().equalsIgnoreCase(scope.getHost()) && proxy.port() == scope.getPort() ? login : null);
            }
        });
        return builder.build();
    }

    private static HttpRoute route(HttpHost target, OutboundProxy proxy, HttpHost proxyHost) {
        boolean secure = "https".equalsIgnoreCase(target.getSchemeName());
        int port = target.getPort() != -1 ? target.getPort() : secure ? 443 : 80;
        HttpHost withPort = new HttpHost(target.getSchemeName(), target.getHostName(), port);
        return proxy.isBypassedFor(target.getHostName())
                ? new HttpRoute(withPort, null, secure)
                : new HttpRoute(withPort, null, proxyHost, secure);
    }

    @Override
    public void close() {
        current.client().close();
    }

    @Override
    public String clientName() {
        return "MegaRepo";
    }
}
