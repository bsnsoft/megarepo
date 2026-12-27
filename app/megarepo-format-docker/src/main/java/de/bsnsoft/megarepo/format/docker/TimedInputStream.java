package de.bsnsoft.megarepo.format.docker;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A response body where every read ends. The timeout of a request is satisfied as soon as
 * the headers are there; an upstream that then stops sending would block the reading thread,
 * and everybody who waits for the same layer, forever.
 */
final class TimedInputStream extends FilterInputStream {

    /** One thread is enough: it only closes streams that ran into their timeout. */
    private static final ScheduledThreadPoolExecutor WATCHDOG = new ScheduledThreadPoolExecutor(1, task -> {
        var thread = new Thread(task, "docker-upstream-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    static {
        WATCHDOG.setRemoveOnCancelPolicy(true);
    }

    private final Duration timeout;
    private final String host;
    private volatile boolean timedOut;

    TimedInputStream(InputStream in, Duration timeout, String host) {
        super(in);
        this.timeout = timeout;
        this.host = host;
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        ScheduledFuture<?> alarm = WATCHDOG.schedule(this::abort, timeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            int count = in.read(buffer, offset, length);
            // Closing the stream can look like its regular end to the reader.
            if (timedOut) {
                throw new IOException("closed");
            }
            return count;
        } catch (IOException e) {
            throw timedOut || e instanceof SocketTimeoutException
                    ? new IOException("%s has sent nothing for %d s".formatted(host, timeout.toSeconds()), e)
                    : e;
        } finally {
            alarm.cancel(false);
        }
    }

    private void abort() {
        timedOut = true;
        try {
            in.close();
        } catch (IOException e) {
            // The reader is told through timedOut.
        }
    }
}
