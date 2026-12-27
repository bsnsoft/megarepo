package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import javax.net.ssl.SSLHandshakeException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpstreamAvailabilityTest {

    private static final Duration PAUSE = Duration.ofSeconds(30);

    private final AtomicLong clock = new AtomicLong(Long.MAX_VALUE - 1000); // nanoTime may overflow
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final UpstreamAvailability availability = new UpstreamAvailability(PAUSE, meters, clock::get);

    private final RepositoryConfig central = proxy("central", Map.of());
    private final AtomicInteger requests = new AtomicInteger();

    static Stream<IOException> failuresThatMeanNobodyIsThere() {
        var refused = new ConnectException("Connection refused");
        var unknownHost = new ConnectException();
        unknownHost.initCause(new ConnectException().initCause(new UnresolvedAddressException()));
        return Stream.of(
                refused,
                unknownHost,
                new UpstreamTimeoutException("no connection", new HttpConnectTimeoutException("timed out")),
                new UpstreamTimeoutException("no answer", new HttpTimeoutException("timed out")));
    }

    @ParameterizedTest
    @MethodSource("failuresThatMeanNobodyIsThere")
    void unreachableUpstream_isSkippedForThePause(IOException failure) {
        assertThrows(failure.getClass(), () -> ask(central, failure));

        for (int second = 0; second < 30; second++) {
            assertThrows(UpstreamUnavailableException.class, () -> ask(central, 200));
            advance(Duration.ofSeconds(1));
        }
        assertEquals(1, requests.get());
        assertEquals(30, meters.counter("megarepo.proxy.upstream.skipped", "repository", "central").count());

        assertEquals(200, askSuccessfully(central, 200));
        assertEquals(200, askSuccessfully(central, 200));
        assertEquals(3, requests.get());
    }

    @Test
    void reason_isUnderstandable_andDoesNotNameTheUrl() {
        var unknownHost = new ConnectException("https://user:secret@nexus.internal/");
        unknownHost.initCause(new UnresolvedAddressException());
        assertThrows(IOException.class, () -> ask(central, unknownHost));
        advance(Duration.ofSeconds(10));

        var skipped = assertThrows(UpstreamUnavailableException.class, () -> ask(central, 200));

        assertEquals("The upstream of proxy repository 'central' is unavailable: "
                + "its host name cannot be resolved. Next try in 20 s.", skipped.getMessage());
        assertEquals(Optional.of("its host name cannot be resolved"), availability.outageOf("central"));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 429, 500, 503})
    void anyAnswer_meansTheUpstreamIsThere(int status) {
        assertEquals(status, askSuccessfully(central, status));
        assertEquals(200, askSuccessfully(central, 200));

        // also after an outage
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));
        advance(PAUSE);
        assertEquals(status, askSuccessfully(central, status));
        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void failuresThatSayNothingAboutTheNextRequest_doNotCount() {
        assertThrows(IOException.class, () -> ask(central, new IOException("Connection reset")));
        assertThrows(IOException.class, () -> ask(central, new SSLHandshakeException("certificate expired")));
        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void afterThePause_exactlyOneRequestTries_whileTheOthersKeepSkipping() throws IOException {
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));
        advance(PAUSE);

        availability.ask(central, () -> {
            // The probe takes longer than another pause
            advance(PAUSE.multipliedBy(2));
            var skipped = assertThrows(UpstreamUnavailableException.class, () -> ask(central, 200));
            assertTrue(skipped.getMessage().endsWith("It is being tried again right now."), skipped.getMessage());
            return response(200);
        });

        assertEquals(1, requests.get(), "nobody but the probe");
        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void failedProbe_startsTheNextPause() {
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));
        advance(PAUSE);
        assertThrows(ConnectException.class, () -> ask(central, new ConnectException()));

        advance(PAUSE.minusSeconds(1));
        assertThrows(UpstreamUnavailableException.class, () -> ask(central, 200));
        advance(Duration.ofSeconds(1));
        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void probeThatEndsUnexpectedly_letsTheNextRequestTry() {
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));
        advance(PAUSE);
        assertThrows(IllegalStateException.class, () -> availability.ask(central, () -> {
            throw new IllegalStateException("bug");
        }));
        assertThrows(IOException.class, () -> ask(central, new IOException("Connection reset")));

        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void oneHangingRequest_doesNotStopTheOthers() {
        assertThrows(UpstreamTimeoutException.class, () -> availability.ask(central, () -> {
            advance(Duration.ofSeconds(30));
            assertEquals(200, askSuccessfully(central, 200));
            advance(Duration.ofSeconds(30));
            throw new UpstreamTimeoutException("no answer", null);
        }));

        assertEquals(200, askSuccessfully(central, 200));
    }

    @Test
    void downloadThatFallsSilent_countsAsWell() throws IOException {
        var response = availability.ask(central, () -> new RemoteHttpClient.RemoteResponse(200, new InputStream() {
            @Override
            public int read() throws IOException {
                throw new UpstreamTimeoutException("Upstream sent nothing", null);
            }
        }, 1000, "application/zip"));
        assertEquals(Optional.empty(), availability.outageOf("central"));

        assertThrows(IOException.class, () -> response.body().readAllBytes());

        assertEquals(Optional.of("it stopped sending in the middle of a download"), availability.outageOf("central"));
    }

    @Test
    void repositories_doNotAffectEachOther() {
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));

        assertEquals(200, askSuccessfully(proxy("other", Map.of()), 200));
    }

    @Test
    void newProxySettings_areTriedAtOnce() {
        assertThrows(IOException.class, () -> ask(central, new ConnectException()));

        assertEquals(200, askSuccessfully(proxy("central", Map.of("remoteUrl", "https://mirror.example.com")), 200));
    }

    @Test
    void zeroPause_switchesItOff_globallyOrForOneRepository() {
        var disabled = new UpstreamAvailability(Duration.ZERO, new SimpleMeterRegistry(), clock::get);
        assertThrows(ConnectException.class, () -> disabled.ask(central, () -> {
            throw new ConnectException();
        }));
        assertEquals(Optional.empty(), disabled.outageOf("central"));

        var alwaysAsk = proxy("always", Map.of("unreachablePauseSeconds", 0));
        assertThrows(ConnectException.class, () -> ask(alwaysAsk, new ConnectException()));
        assertEquals(200, askSuccessfully(alwaysAsk, 200));

        var longer = proxy("longer", Map.of("unreachablePauseSeconds", 300));
        assertThrows(ConnectException.class, () -> ask(longer, new ConnectException()));
        advance(Duration.ofSeconds(299));
        assertThrows(UpstreamUnavailableException.class, () -> ask(longer, 200));
    }

    @Test
    void state_isVisibleAsAMetric() {
        askSuccessfully(central, 200);
        assertEquals(0, gauge("unavailable"));

        assertThrows(IOException.class, () -> ask(central, new ConnectException()));
        assertEquals(1, gauge("unavailable"));

        advance(PAUSE);
        askSuccessfully(central, 200);
        assertEquals(0, gauge("unavailable"));
    }

    // ── Groups in a hurry ───────────────────────────────────────────────────

    @Test
    void slowUpstream_isPassedOverByThoseInAHurryOnly() {
        assertTrue(hurried(new UpstreamTooSlowException("no answer", null)));
        assertEquals(1, gauge("slow"));

        assertTrue(hurried(200), "does not wait");
        assertEquals(1, requests.get());
        assertEquals(200, askSuccessfully(central, 200), "has the time");

        advance(PAUSE);
        assertFalse(hurried(200), "one of them tries again");
        assertEquals(0, gauge("slow"));
        assertFalse(hurried(200));
    }

    @Test
    void slowUpstream_isTriedByOneHurriedRequestPerPause() {
        assertTrue(hurried(new UpstreamTooSlowException("no answer", null)));
        advance(PAUSE);
        assertTrue(hurried(new UpstreamTooSlowException("no answer", null)));

        assertTrue(hurried(200));
        assertEquals(2, requests.get());
    }

    @Test
    void upstreamKnownToBeSilent_isStillSilentIfAHurriedProbeSaysSo() {
        assertThrows(IOException.class, () -> ask(central, new UpstreamTimeoutException("no answer", null)));
        advance(PAUSE);
        assertTrue(hurried(new UpstreamTooSlowException("no answer", null)));

        assertThrows(UpstreamUnavailableException.class, () -> ask(central, 200));
    }

    // ── Fixture ─────────────────────────────────────────────────────────────

    /** @return whether the request gave up waiting */
    private boolean hurried(Object outcome) {
        return UpstreamPatience.limitedTo(Duration.ofSeconds(10), () -> {
            try {
                return outcome instanceof IOException failure ? ask(central, failure) : ask(central, (int) outcome);
            } catch (IOException e) {
                return -1;
            }
        }).ranOut();
    }

    private int ask(RepositoryConfig repo, int status) throws IOException {
        return availability.ask(repo, () -> {
            requests.incrementAndGet();
            return response(status);
        }).statusCode();
    }

    private int ask(RepositoryConfig repo, IOException failure) throws IOException {
        return availability.ask(repo, () -> {
            requests.incrementAndGet();
            throw failure;
        }).statusCode();
    }

    private int askSuccessfully(RepositoryConfig repo, int status) {
        try {
            return ask(repo, status);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static RemoteHttpClient.RemoteResponse response(int status) {
        return new RemoteHttpClient.RemoteResponse(status, InputStream.nullInputStream(), 0, "text/plain");
    }

    private double gauge(String state) {
        return meters.get("megarepo.proxy.upstream." + state).tag("repository", "central").gauge().value();
    }

    private void advance(Duration duration) {
        clock.addAndGet(duration.toNanos());
    }

    private static RepositoryConfig proxy(String name, Map<String, Object> settings) {
        var proxy = new HashMap<String, Object>(Map.of("remoteUrl", "https://repo.example.com"));
        proxy.putAll(settings);
        return new RepositoryConfig(
                UUID.randomUUID(), name, "maven2", RepositoryType.PROXY, true, "default", Map.of("proxy", proxy));
    }
}
