package de.bsnsoft.megarepo.repository.proxy;

import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The body of an upstream response, with two guarantees:
 *
 * <ul>
 *   <li><b>A read ends.</b> The timeout of a request is satisfied as soon as the
 *       response headers are there. An upstream that stops sending in the
 *       middle of the body would block the reading thread, and with it
 *       everyone who waits for the same artifact. Here every single read has to
 *       produce something within the timeout. The clock only runs while a read is
 *       waiting for the network, so neither the size of an artifact nor a slow
 *       consumer counts against it.
 *   <li><b>The end is the end.</b> When the upstream announced a length, end of
 *       stream is only reported after that many bytes. A cut-off transfer is an
 *       {@link IOException}, never a short artifact.
 * </ul>
 */
final class UpstreamBodyStream extends FilterInputStream {

    /** One thread is enough: it only ever closes streams that ran into their timeout. */
    private static final ScheduledThreadPoolExecutor WATCHDOG = createWatchdog();

    private final long expectedLength;
    private final Duration readTimeout;

    private long received;
    private volatile boolean timedOut;

    /**
     * @param expectedLength the announced {@code Content-Length}, or -1 if unknown
     * @param readTimeout    how long one read may wait for the next bytes
     */
    UpstreamBodyStream(InputStream body, long expectedLength, Duration readTimeout) {
        super(body);
        this.expectedLength = expectedLength;
        this.readTimeout = readTimeout;
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        int count = read(single, 0, 1);
        return count < 0 ? -1 : single[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        ScheduledFuture<?> timeout =
                WATCHDOG.schedule(this::abort, readTimeout.toMillis(), TimeUnit.MILLISECONDS);
        int count;
        try {
            count = in.read(buffer, offset, length);
        } catch (SocketTimeoutException e) {
            throw stalled(e);
        } catch (IOException e) {
            throw timedOut ? stalled(e) : e;
        } finally {
            timeout.cancel(false);
        }
        // Closing the stream from the watchdog may surface as end of stream rather
        // than as an exception. Taking that for the end would store half a file.
        if (timedOut) {
            throw stalled(null);
        }
        if (count < 0) {
            requireComplete();
        } else {
            received += count;
        }
        return count;
    }

    /** Reads instead of delegating, so that skipped bytes are timed and counted as well. */
    @Override
    public long skip(long count) throws IOException {
        byte[] discarded = new byte[(int) Math.min(8192, Math.max(count, 0))];
        long skipped = 0;
        while (skipped < count) {
            int read = read(discarded, 0, (int) Math.min(discarded.length, count - skipped));
            if (read < 0) {
                break;
            }
            skipped += read;
        }
        return skipped;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    private void requireComplete() throws EOFException {
        if (expectedLength >= 0 && received != expectedLength) {
            // Ends up in the response to the client, so it does not name the upstream URL.
            throw new EOFException("Upstream closed the connection after %d of %d bytes"
                    .formatted(received, expectedLength));
        }
    }

    private UpstreamTimeoutException stalled(IOException cause) {
        return new UpstreamTimeoutException(
                "Upstream sent nothing for %d ms after %d bytes".formatted(readTimeout.toMillis(), received), cause);
    }

    private void abort() {
        timedOut = true;
        try {
            in.close();
        } catch (IOException ignored) {
            // The reader is told through timedOut; there is nobody else to tell.
        }
    }

    private static ScheduledThreadPoolExecutor createWatchdog() {
        var executor = new ScheduledThreadPoolExecutor(1, task -> {
            var thread = new Thread(task, "upstream-read-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        // One task per read, nearly all of them cancelled within milliseconds.
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
