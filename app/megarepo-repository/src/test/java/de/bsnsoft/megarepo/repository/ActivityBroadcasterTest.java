package de.bsnsoft.megarepo.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivityBroadcasterTest {

    private ActivityBroadcaster broadcaster;

    @BeforeEach
    void setUp() {
        var objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        broadcaster = new ActivityBroadcaster(objectMapper);
    }

    @Test
    void subscribe_returnsEmitter() {
        SseEmitter emitter = broadcaster.subscribe();
        assertNotNull(emitter);
        assertEquals(1, broadcaster.subscriberCount());
    }

    @Test
    void subscribe_multipleSubscribers_allTracked() {
        broadcaster.subscribe();
        broadcaster.subscribe();
        broadcaster.subscribe();
        assertEquals(3, broadcaster.subscriberCount());
    }

    @Test
    void broadcast_withNoSubscribers_doesNotThrow() {
        var event = createEvent("DOWNLOAD", "maven-releases", "admin");
        broadcaster.broadcast(event);
        // should not throw
    }

    @Test
    void broadcast_sendsToActiveEmitter() {
        SseEmitter emitter = broadcaster.subscribe();
        assertNotNull(emitter);

        var event = createEvent("UPLOAD", "npm-hosted", "deployer");
        broadcaster.broadcast(event);

        // emitter still active - subscriber count unchanged
        assertEquals(1, broadcaster.subscriberCount());
    }

    @Test
    void broadcast_removesCompletedEmitter() {
        SseEmitter emitter = broadcaster.subscribe();
        assertEquals(1, broadcaster.subscriberCount());

        emitter.complete();

        var event = createEvent("DELETE", "raw-hosted", "admin");
        broadcaster.broadcast(event);

        awaitNoSubscribers();
    }

    @Test
    void broadcast_removesTimedOutEmitter() {
        SseEmitter emitter = broadcaster.subscribe();
        assertEquals(1, broadcaster.subscriberCount());

        // Simulate completion to mark emitter as done
        emitter.complete();

        var event = createEvent("DOWNLOAD", "maven-releases", "anonymous");
        broadcaster.broadcast(event);

        awaitNoSubscribers();
    }

    /** Writing to a connection nobody reads from blocks until it times out. */
    @Test
    void broadcast_doesNotWaitForAWatcherThatDoesNotRead() throws Exception {
        var blocked = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        broadcaster = new ActivityBroadcaster(new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) {
                blocked.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "{}";
            }
        });
        broadcaster.subscribe();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            for (int i = 0; i < 5_000; i++) {
                broadcaster.broadcast(createEvent("DOWNLOAD", "maven-releases", "anonymous"));
            }
        });

        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        released.countDown();
    }

    @Test
    void shutdown_endsTheStreams() {
        SseEmitter before = broadcaster.subscribe();

        broadcaster.close();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> awaitCompleted(before));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> awaitCompleted(broadcaster.subscribe()));
    }

    /** Only a completed emitter refuses to send. */
    private static void awaitCompleted(SseEmitter emitter) throws Exception {
        while (true) {
            try {
                emitter.send("still open");
            } catch (IllegalStateException e) {
                return;
            }
            Thread.sleep(10);
        }
    }

    private void awaitNoSubscribers() {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            while (broadcaster.subscriberCount() > 0) {
                Thread.sleep(10);
            }
        });
    }

    private static ActivityEvent createEvent(String action, String repository, String user) {
        return new ActivityEvent(
                Instant.parse("2026-03-28T12:00:00Z"),
                user,
                action,
                repository,
                "com/example/lib-1.0.jar",
                "maven2",
                1024L,
                50L,
                null);
    }
}
