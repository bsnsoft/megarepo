package de.bsnsoft.megarepo.repository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class WriteBehindQueueTest {

    private final List<Integer> written = Collections.synchronizedList(new ArrayList<>());
    private final List<Integer> batchSizes = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch databaseAnswers = new CountDownLatch(1);
    private final CountDownLatch writing = new CountDownLatch(1);
    private WriteBehindQueue<Integer> queue;

    @AfterEach
    void close() {
        databaseAnswers.countDown();
        queue.close();
    }

    @Test
    @DisplayName("the caller does not wait for the database, and what has piled up is written together")
    void writesInBatches() throws Exception {
        queue = queue(1000, this::writeWhenTheDatabaseAnswers);

        // Returns although nothing can be written yet.
        IntStream.range(0, 1000).forEach(queue::add);
        assertThat(written).isEmpty();
        databaseAnswers.countDown();
        queue.close();

        assertThat(written).containsExactlyElementsOf(IntStream.range(0, 1000).boxed().toList());
        assertThat(batchSizes).hasSizeLessThanOrEqualTo(5);
    }

    @Test
    @DisplayName("when the queue is full, the caller writes the item itself")
    void overflowIsWrittenByTheCaller() throws Exception {
        var caller = Thread.currentThread();
        queue = queue(2, items -> {
            if (Thread.currentThread() == caller) {
                store(items);
            } else {
                writeWhenTheDatabaseAnswers(items);
            }
        });
        queue.add(0);
        writing.await();
        queue.add(1);
        queue.add(2);

        queue.add(3);
        assertThat(written).containsExactly(3);

        databaseAnswers.countDown();
        queue.close();
        assertThat(written).containsExactlyInAnyOrder(0, 1, 2, 3);
    }

    @Test
    @DisplayName("nothing is lost when many add and the queue is closed at the same time")
    void nothingIsLostOnClose() {
        queue = queue(50, this::store);
        try (var callers = Executors.newFixedThreadPool(8)) {
            for (int caller = 0; caller < 8; caller++) {
                int first = caller * 5000;
                callers.submit(() -> IntStream.range(first, first + 5000).forEach(queue::add));
            }
            queue.close();
        }

        assertThat(written).hasSize(40_000).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("while the database is away, the items wait for it")
    void waitsForTheDatabase() throws Exception {
        var away = new AtomicBoolean(true);
        var refused = new CountDownLatch(1);
        queue = queue(100, items -> {
            if (away.get()) {
                refused.countDown();
                throw new DataAccessResourceFailureException("connection refused");
            }
            store(items);
        });
        queue.add(1);
        queue.add(2);
        assertThat(refused.await(10, TimeUnit.SECONDS)).isTrue();

        away.set(false);
        queue.close();

        assertThat(written).containsExactly(1, 2);
    }

    @Test
    @DisplayName("a moment without memory does not end the writing")
    void outOfMemory() {
        var first = new AtomicBoolean(true);
        queue = queue(100, items -> {
            if (first.getAndSet(false)) {
                throw new OutOfMemoryError("Java heap space");
            }
            store(items);
        });
        queue.add(1);
        queue.close();

        assertThat(written).containsExactly(1);
    }

    @Test
    @DisplayName("an item the database refuses does not take the others with it")
    void refusedItem() {
        queue = queue(100, items -> {
            if (items.contains(2)) {
                throw new DataIntegrityViolationException("value too long");
            }
            store(items);
        });
        IntStream.rangeClosed(1, 4).forEach(queue::add);
        queue.close();

        assertThat(written).containsExactly(1, 3, 4);
    }

    @Test
    @DisplayName("a failed write never reaches the request that caused it")
    void addDoesNotThrow() {
        queue = queue(100, items -> {
            throw new IllegalStateException("broken");
        });
        queue.close();

        queue.add(1);

        assertThat(written).isEmpty();
    }

    private static WriteBehindQueue<Integer> queue(int capacity, Consumer<List<Integer>> writer) {
        return new WriteBehindQueue<>("test", capacity, writer);
    }

    private void store(List<Integer> items) {
        batchSizes.add(items.size());
        written.addAll(items);
    }

    private void writeWhenTheDatabaseAnswers(List<Integer> items) {
        writing.countDown();
        try {
            databaseAnswers.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        store(items);
    }
}
