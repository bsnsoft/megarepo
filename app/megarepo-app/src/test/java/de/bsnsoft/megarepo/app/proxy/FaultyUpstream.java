package de.bsnsoft.megarepo.app.proxy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An upstream on the loopback interface that fails in the way its URL asks for:
 * {@code http://127.0.0.1:port/<fault>/path/of/the/artifact}.
 *
 * <p>Written on bare sockets, because an HTTP server library does its best not to
 * send what half of these faults consist of.
 */
final class FaultyUpstream implements AutoCloseable {

    enum Fault {
        /** Not a fault: delivers {@link #contentOf}. */
        NONE,
        NOT_FOUND,
        SERVER_ERROR,
        /** Accepts the request and never answers. */
        SILENT,
        /** Announces a body, sends half of it, then nothing more. */
        STALLED_BODY,
        /** Announces a body, sends half of it, hangs up. */
        CUT_BODY,
        /** Nobody is listening. */
        UNREACHABLE
    }

    private final ServerSocket server;
    private final ExecutorService connections = Executors.newCachedThreadPool(task -> {
        var thread = new Thread(task, "faulty-upstream");
        thread.setDaemon(true);
        return thread;
    });
    private final CountDownLatch closed = new CountDownLatch(1);
    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();

    FaultyUpstream() throws IOException {
        server = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
        connections.submit(() -> {
            while (!server.isClosed()) {
                Socket socket = server.accept();
                connections.submit(() -> serve(socket));
            }
            return null;
        });
    }

    /** The {@code remoteUrl} of a proxy repository that gets this fault. */
    String url(Fault fault) {
        int port = fault == Fault.UNREACHABLE ? unusedPort() : server.getLocalPort();
        return "http://127.0.0.1:" + port + "/" + fault;
    }

    /** What {@link Fault#NONE} delivers for a path: different for every path, and always the same. */
    static byte[] contentOf(String path) {
        return ("content of " + path + "\n").repeat(2000).getBytes(StandardCharsets.UTF_8);
    }

    int requestsFor(String path) {
        AtomicInteger count = requests.get(path);
        return count == null ? 0 : count.get();
    }

    private void serve(Socket socket) {
        try (socket) {
            var request = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String[] target = request.readLine().split(" ")[1].substring(1).split("/", 2);
            for (String header = request.readLine(); header != null && !header.isEmpty(); ) {
                header = request.readLine();
            }
            String path = target[1];
            requests.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
            answer(Fault.valueOf(target[0]), contentOf(path), socket.getOutputStream());
        } catch (Exception ignored) {
            // MegaRepo gave up on us, as it should
        }
    }

    private void answer(Fault fault, byte[] content, OutputStream out) throws Exception {
        switch (fault) {
            case NONE -> {
                head(out, "200 OK", content.length);
                out.write(content);
            }
            case NOT_FOUND -> head(out, "404 Not Found", 0);
            case SERVER_ERROR -> head(out, "500 Internal Server Error", 0);
            case SILENT -> closed.await();
            case STALLED_BODY -> {
                head(out, "200 OK", content.length);
                out.write(content, 0, content.length / 2);
                out.flush();
                closed.await();
            }
            case CUT_BODY -> {
                head(out, "200 OK", content.length);
                out.write(content, 0, content.length / 2);
            }
            case UNREACHABLE -> throw new IllegalStateException("answered on a port nobody listens on");
        }
        out.flush();
    }

    private static void head(OutputStream out, String status, int contentLength) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: application/octet-stream\r\nContent-Length: "
                + contentLength + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static int unusedPort() {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws IOException {
        closed.countDown();
        server.close();
        connections.shutdownNow();
    }
}
