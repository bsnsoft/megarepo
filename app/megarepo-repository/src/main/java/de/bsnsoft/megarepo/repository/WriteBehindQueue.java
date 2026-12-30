package de.bsnsoft.megarepo.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.NonTransientDataAccessResourceException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Takes small writes off the request thread and hands them to the database in batches.
 *
 * <p>Nothing is dropped to keep up: when the queue is full, {@link #add} writes the item
 * itself, which slows the caller down to what the database can take. If the database is
 * away, the items wait for it. An item is only given up if the database refuses it, which
 * is logged. {@link #close} writes what is left. What a killed process had not written yet
 * is lost; that is the last moment's worth, since the queue is emptied continuously.
 */
final class WriteBehindQueue<T> implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WriteBehindQueue.class);

    private static final int MAX_BATCH = 500;
    private static final long POLL_MILLIS = 200;
    private static final long FIRST_RETRY_MILLIS = 500;
    private static final long LONGEST_RETRY_MILLIS = 30_000;
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(10);

    private final String name;
    private final BlockingQueue<T> queue;
    private final Consumer<List<T>> writer;
    private final Thread thread;
    private final CountDownLatch closed = new CountDownLatch(1);

    /** @param writer stores all given items or throws and stores none */
    WriteBehindQueue(String name, int capacity, Consumer<List<T>> writer) {
        this.name = name;
        this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
        this.writer = writer;
        this.thread = Thread.ofPlatform().daemon().name(name + "-writer").start(this::drain);
    }

    /** Never throws; a write that fails here is logged. */
    void add(T item) {
        if (offer(item)) {
            return;
        }
        try {
            writer.accept(List.of(item));
        } catch (RuntimeException e) {
            log.error("{}: could not store {}", name, item, e);
        }
    }

    /** Synchronized with {@link #close}, so that nothing is added after the last look at the queue. */
    private synchronized boolean offer(T item) {
        return !isClosed() && queue.offer(item);
    }

    private boolean isClosed() {
        return closed.getCount() == 0;
    }

    private void drain() {
        try {
            while (!isClosed() || !queue.isEmpty()) {
                T first = queue.poll(POLL_MILLIS, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                var batch = new ArrayList<T>();
                batch.add(first);
                queue.drainTo(batch, MAX_BATCH - 1);
                write(batch);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void write(List<T> batch) throws InterruptedException {
        for (long wait = FIRST_RETRY_MILLIS; ; wait = Math.min(wait * 2, LONGEST_RETRY_MILLIS)) {
            try {
                writer.accept(batch);
                return;
            } catch (RuntimeException e) {
                if (!isOutage(e)) {
                    writeOneByOne(batch, e);
                    return;
                }
                log.warn("{}: the database is not available, {} entries are waiting: {}",
                        name, batch.size() + queue.size(), e.getMessage());
            } catch (OutOfMemoryError e) {
                // Of some request, most likely, which has failed by that. This thread has to go on.
                log.warn("{}: not enough memory, {} entries are waiting", name, batch.size() + queue.size());
            }
            if (closed.await(wait, TimeUnit.MILLISECONDS)) {
                TimeUnit.MILLISECONDS.sleep(FIRST_RETRY_MILLIS);
            }
        }
    }

    /** So that one item the database refuses does not take the others with it. */
    private void writeOneByOne(List<T> batch, RuntimeException failure) throws InterruptedException {
        if (batch.size() == 1) {
            log.error("{}: could not store {}", name, batch.getFirst(), failure);
            return;
        }
        for (T item : batch) {
            write(List.of(item));
        }
    }

    private static boolean isOutage(RuntimeException e) {
        return e instanceof TransientDataAccessException
                || e instanceof RecoverableDataAccessException
                || e instanceof NonTransientDataAccessResourceException
                || e instanceof CannotCreateTransactionException
                || e instanceof TransactionSystemException;
    }

    /** Writes what is waiting. Items added from now on are written by the caller. */
    @Override
    public void close() {
        synchronized (this) {
            closed.countDown();
        }
        try {
            if (!thread.join(CLOSE_TIMEOUT)) {
                log.error("{}: the database did not take the last entries in time, at least {} are lost",
                        name, queue.size() + 1);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
