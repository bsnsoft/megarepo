package de.bsnsoft.megarepo.repository;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Shows what happens to whoever is watching.
 *
 * <p>A watcher that has stopped reading blocks whoever writes to it until the connection times
 * out. That must not be a download, so a thread of its own does the sending. What it cannot keep
 * up with is not shown: the audit log has everything.
 */
@Component
public class ActivityBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(ActivityBroadcaster.class);

    private static final int WAITING_EVENTS = 1_000;

    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final ObjectMapper objectMapper;
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(WAITING_EVENTS),
            Thread.ofPlatform().daemon().name("activity-sender").factory(),
            new ThreadPoolExecutor.DiscardPolicy());
    private volatile boolean closed;

    public ActivityBroadcaster(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public SseEmitter subscribe() {
        var emitter = new SseEmitter(0L); // no timeout
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        if (closed) {
            emitter.complete();
        }
        return emitter;
    }

    /** Returns at once. */
    public void broadcast(ActivityEvent event) {
        if (!emitters.isEmpty()) {
            sender.execute(() -> send(event));
        }
    }

    private void send(ActivityEvent event) {
        for (SseEmitter emitter : emitters) {
            if (closed) {
                return;
            }
            try {
                String json = objectMapper.writeValueAsString(event);
                emitter.send(SseEmitter.event().name("activity").data(json));
            } catch (IOException | IllegalStateException e) {
                emitters.remove(emitter);
                log.debug("Removing dead SSE emitter: {}", e.getMessage());
            }
        }
    }

    /**
     * An open stream is a request that never ends by itself, and the web server waits for the
     * requests that are still running before it stops. This event comes before that.
     */
    @EventListener(ContextClosedEvent.class)
    void close() {
        closed = true;
        sender.getQueue().clear();
        sender.execute(() -> emitters.forEach(SseEmitter::complete));
        sender.shutdown();
    }

    int subscriberCount() {
        return emitters.size();
    }
}
