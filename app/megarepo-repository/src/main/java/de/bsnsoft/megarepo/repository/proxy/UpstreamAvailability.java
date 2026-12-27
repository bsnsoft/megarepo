package de.bsnsoft.megarepo.repository.proxy;

import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Remembers which upstreams cannot be reached, so that not every request finds out
 * for itself by waiting for a timeout.
 *
 * <p>After a failed connection or a timeout, the upstream of that proxy repository is
 * skipped for a while ({@code megarepo.proxy.unreachable-pause}). Then a single request
 * tries it, and the others go on skipping until that one has an answer. Any answer ends
 * the outage, also a 404, a 401 or a 500: the upstream is there, whatever it says.
 *
 * <p>An upstream that is merely too slow for a group in a hurry ({@link UpstreamPatience})
 * is a milder case: only such groups pass it over, everybody else still waits for it.
 *
 * <p>The state belongs to this instance and is gone after a restart.
 */
@Component
public class UpstreamAvailability {

    private static final Logger log = LoggerFactory.getLogger(UpstreamAvailability.class);

    /** A request to an upstream. Returns once the response headers are there. */
    @FunctionalInterface
    public interface UpstreamCall {
        RemoteHttpClient.RemoteResponse send() throws IOException;
    }

    /**
     * All times are on the {@link System#nanoTime} scale.
     *
     * @param reason  what went wrong, for people
     * @param since   when the outage was noticed
     * @param retryAt when the next request may try
     * @param probing whether that request is under way
     * @param proxy   the proxy settings it happened with; new settings deserve a new try
     */
    private record Outage(String reason, long since, long retryAt, boolean probing, Object proxy) {

        Outage withProbing(boolean value) {
            return new Outage(reason, since, retryAt, value, proxy);
        }
    }

    /** What is known about the upstream of one proxy repository. Guarded by its own monitor. */
    private static final class Upstream {
        private Outage outage;
        private Long slowUntil;
        private Long lastAnswer;
        private Counter skipped;
    }

    /** By repository name, which is what the meters are tagged with. */
    private final Map<String, Upstream> upstreams = new ConcurrentHashMap<>();
    private final UpstreamHealth health = new UpstreamHealth();
    private final Duration defaultPause;
    private final MeterRegistry meters;
    private final LongSupplier clock;

    @Autowired
    public UpstreamAvailability(
            @Value("${megarepo.proxy.unreachable-pause:30s}") Duration defaultPause, MeterRegistry meters) {
        this(defaultPause, meters, System::nanoTime);
    }

    /** Test seam: lets tests step over the pause without sleeping. */
    UpstreamAvailability(Duration defaultPause, MeterRegistry meters, LongSupplier clock) {
        this.defaultPause = defaultPause;
        this.meters = meters;
        this.clock = clock;
    }

    /**
     * Sends the request, unless the upstream is known not to answer.
     *
     * @throws UpstreamUnavailableException if the upstream was skipped
     * @throws UpstreamTooSlowException     if a request in a hurry stopped waiting, or did not start to
     */
    public RemoteHttpClient.RemoteResponse ask(RepositoryConfig repo, UpstreamCall call) throws IOException {
        boolean hurried = UpstreamPatience.limit().isPresent();
        boolean probe = admit(repo, hurried);
        long start = now();
        boolean settled = false;
        try {
            RemoteHttpClient.RemoteResponse response = call.send();
            answered(repo, hurried);
            settled = true;
            if (response != null) {
                health.answered(repo.id(), response.statusCode());
            }
            return watched(repo, response);
        } catch (UpstreamTooSlowException e) {
            UpstreamPatience.runOut();
            if (!probe) {
                tooSlow(repo, start);
                throw e;
            }
            // Known to be silent, and still is.
            settled = true;
            failed(repo, "it does not answer (timeout)", start);
            health.failed(repo.id(), e);
            throw e;
        } catch (IOException e) {
            health.failed(repo.id(), e);
            Optional<String> reason = reasonIfUnreachable(e);
            if (reason.isPresent()) {
                settled = true;
                failed(repo, reason.get(), start);
            }
            throw e;
        } finally {
            if (probe && !settled) {
                endProbe(repo);
            }
        }
    }

    /**
     * Sends the request at once, also if the upstream is being skipped. Somebody wants to know
     * how it is; if it answers, that is the end of the outage for everybody else as well.
     */
    public void check(RepositoryConfig repo, UpstreamCall call) {
        long start = now();
        try {
            RemoteHttpClient.RemoteResponse response = call.send();
            answered(repo, false);
            health.answered(repo.id(), response.statusCode());
        } catch (IOException e) {
            reasonIfUnreachable(e).ifPresent(reason -> failed(repo, reason, start));
            health.failed(repo.id(), e);
        }
    }

    /** What the last requests to the upstreams have shown, for people. */
    public UpstreamHealth health() {
        return health;
    }

    /** An upstream can also start to answer and then fall silent. */
    private RemoteHttpClient.RemoteResponse watched(RepositoryConfig repo, RemoteHttpClient.RemoteResponse response) {
        if (response == null || response.body() == null) {
            return response;
        }
        long answeredAt = now();
        var body = new FilterInputStream(response.body()) {
            @Override
            public int read() throws IOException {
                try {
                    return super.read();
                } catch (UpstreamTimeoutException e) {
                    failed(repo, "it stopped sending in the middle of a download", answeredAt);
                    health.failed(repo.id(), "stops sending in the middle of a download");
                    throw e;
                }
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                try {
                    return super.read(buffer, offset, length);
                } catch (UpstreamTimeoutException e) {
                    failed(repo, "it stopped sending in the middle of a download", answeredAt);
                    health.failed(repo.id(), "stops sending in the middle of a download");
                    throw e;
                }
            }
        };
        return new RemoteHttpClient.RemoteResponse(
                response.statusCode(), body, response.contentLength(), response.contentType());
    }

    /**
     * A group in a hurry gave up on the upstream. For the length of the pause, the
     * others in a hurry do not wait for it either.
     *
     * @param waitingSince when the wait began, as {@link #now} gave it
     */
    void tooSlow(RepositoryConfig repo, long waitingSince) {
        Duration pause = pauseOf(repo);
        Upstream upstream = upstreamOf(repo);
        synchronized (upstream) {
            if (pause.isZero() || upstream.outage != null || answeredSince(upstream, waitingSince)) {
                return;
            }
            upstream.slowUntil = now() + pause.toNanos();
        }
        log.warn("The upstream of proxy repository '{}' takes long to answer. For {} s, groups ask it only "
                + "for what none of their other members has.", repo.name(), pause.toSeconds());
    }

    long now() {
        return clock.getAsLong();
    }

    /**
     * Why requests to the upstream of this proxy repository are currently being skipped,
     * or empty if they are not.
     */
    public Optional<String> outageOf(String repositoryName) {
        Upstream upstream = upstreams.get(repositoryName);
        if (upstream == null) {
            return Optional.empty();
        }
        synchronized (upstream) {
            return isSkipped(upstream) ? Optional.of(upstream.outage.reason()) : Optional.empty();
        }
    }

    /** @return whether this request is the one that tries an unreachable upstream again */
    private boolean admit(RepositoryConfig repo, boolean hurried) throws IOException {
        Upstream upstream = upstreamOf(repo);
        synchronized (upstream) {
            if (upstream.outage != null && !Objects.equals(upstream.outage.proxy(), proxySettings(repo))) {
                upstream.outage = null;
            }
            if (upstream.outage == null) {
                if (hurried && !isItsTurn(upstream, repo)) {
                    UpstreamPatience.runOut();
                    throw new UpstreamTooSlowException(
                            "The upstream of proxy repository '%s' took long to answer a moment ago"
                                    .formatted(repo.name()),
                            null);
                }
                return false;
            }
            if (isSkipped(upstream)) {
                upstream.skipped.increment();
                throw new UpstreamUnavailableException(describe(repo, upstream.outage));
            }
            upstream.outage = upstream.outage.withProbing(true);
        }
        log.debug("Trying the upstream of proxy repository '{}' again", repo.name());
        return true;
    }

    /** Whether a hurried request may wait for a slow upstream. After the pause, one of them does. */
    private boolean isItsTurn(Upstream upstream, RepositoryConfig repo) {
        if (upstream.slowUntil == null) {
            return true;
        }
        if (now() - upstream.slowUntil < 0) {
            return false;
        }
        upstream.slowUntil = now() + pauseOf(repo).toNanos();
        return true;
    }

    private String describe(RepositoryConfig repo, Outage outage) {
        long seconds = Math.max(1, Duration.ofNanos(outage.retryAt() - now()).toSeconds());
        return "The upstream of proxy repository '%s' is unavailable: %s. %s".formatted(
                repo.name(),
                outage.reason(),
                outage.probing() ? "It is being tried again right now." : "Next try in %d s.".formatted(seconds));
    }

    private boolean isSkipped(Upstream upstream) {
        Outage outage = upstream.outage;
        return outage != null && (outage.probing() || now() - outage.retryAt() < 0);
    }

    private boolean isSlow(Upstream upstream) {
        return upstream.outage == null && upstream.slowUntil != null && now() - upstream.slowUntil < 0;
    }

    private void answered(RepositoryConfig repo, boolean hurried) {
        Upstream upstream = upstreamOf(repo);
        Outage ended;
        synchronized (upstream) {
            ended = upstream.outage;
            upstream.outage = null;
            upstream.lastAnswer = now();
            if (hurried) {
                upstream.slowUntil = null;
            }
        }
        if (ended != null) {
            log.info("The upstream of proxy repository '{}' answers again after {} s",
                    repo.name(), Duration.ofNanos(now() - ended.since()).toSeconds());
        }
    }

    private void failed(RepositoryConfig repo, String reason, long since) {
        Duration pause = pauseOf(repo);
        Upstream upstream = upstreamOf(repo);
        boolean first;
        synchronized (upstream) {
            // If it answered somebody else in the meantime, it is there. One slow or
            // unlucky request must not stop a whole build.
            if (pause.isZero() || answeredSince(upstream, since)) {
                upstream.outage = null;
                return;
            }
            long now = now();
            first = upstream.outage == null;
            upstream.slowUntil = null;
            upstream.outage = new Outage(
                    reason, first ? now : upstream.outage.since(), now + pause.toNanos(), false, proxySettings(repo));
        }
        if (first) {
            log.warn("The upstream of proxy repository '{}' is unavailable: {}. Requests skip it for {} s, "
                    + "cached artifacts are still served.", repo.name(), reason, pause.toSeconds());
        } else {
            log.info("The upstream of proxy repository '{}' is still unavailable: {}", repo.name(), reason);
        }
    }

    private void endProbe(RepositoryConfig repo) {
        Upstream upstream = upstreamOf(repo);
        synchronized (upstream) {
            if (upstream.outage != null) {
                upstream.outage = upstream.outage.withProbing(false);
            }
        }
    }

    private static boolean answeredSince(Upstream upstream, long since) {
        return upstream.lastAnswer != null && upstream.lastAnswer - since > 0;
    }

    /**
     * Only failures that cost time or mean "nobody there" count. An upstream that resets
     * a connection or presents a bad certificate fails fast, and fails for a reason that
     * the next request may not run into.
     */
    private static Optional<String> reasonIfUnreachable(IOException failure) {
        if (isCausedBy(failure, UnresolvedAddressException.class) || isCausedBy(failure, UnknownHostException.class)) {
            return Optional.of("its host name cannot be resolved");
        }
        if (isCausedBy(failure, HttpConnectTimeoutException.class)) {
            return Optional.of("it does not accept connections (timeout)");
        }
        if (isCausedBy(failure, ConnectException.class) || isCausedBy(failure, NoRouteToHostException.class)) {
            return Optional.of("the connection failed");
        }
        return isCausedBy(failure, UpstreamTimeoutException.class)
                ? Optional.of("it does not answer (timeout)")
                : Optional.empty();
    }

    private static boolean isCausedBy(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    /** A repository can override the pause with {@code proxy.unreachablePauseSeconds}. */
    private Duration pauseOf(RepositoryConfig repo) {
        return proxySettings(repo) instanceof Map<?, ?> proxy
                        && proxy.get("unreachablePauseSeconds") instanceof Number seconds
                ? Duration.ofSeconds(Math.max(0, seconds.longValue()))
                : defaultPause;
    }

    private static Object proxySettings(RepositoryConfig repo) {
        return repo.attributes().get("proxy");
    }

    private Upstream upstreamOf(RepositoryConfig repo) {
        return upstreams.computeIfAbsent(repo.name(), name -> {
            var upstream = new Upstream();
            gauge("megarepo.proxy.upstream.unavailable", upstream, this::isSkipped)
                    .description("1 while requests to the upstream of a proxy repository are being skipped")
                    .tag("repository", name)
                    .register(meters);
            gauge("megarepo.proxy.upstream.slow", upstream, this::isSlow)
                    .description("1 while groups ask the upstream only for what no other member has")
                    .tag("repository", name)
                    .register(meters);
            upstream.skipped = Counter.builder("megarepo.proxy.upstream.skipped")
                    .description("Requests that did not go to the upstream because it was unavailable")
                    .tag("repository", name)
                    .register(meters);
            return upstream;
        });
    }

    private static Gauge.Builder<Upstream> gauge(String name, Upstream upstream, Predicate<Upstream> state) {
        return Gauge.builder(name, upstream, u -> {
            synchronized (u) {
                return state.test(u) ? 1 : 0;
            }
        });
    }
}
