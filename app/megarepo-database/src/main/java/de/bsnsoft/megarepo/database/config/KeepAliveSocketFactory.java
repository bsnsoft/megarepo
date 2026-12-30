package de.bsnsoft.megarepo.database.config;

import jdk.net.ExtendedSocketOptions;

import javax.net.SocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketOption;

/**
 * Connections to PostgreSQL that notice within a minute when the other machine is gone.
 *
 * <p>If it loses its power or the network, it does not say goodbye. Whoever waits for the result of
 * a statement then waits for ever: the thread, its connection of the pool, and if it is one of the few
 * threads for work in the background, that work as well. A timeout for reading is no way out, because
 * nobody knows how long a statement may take. The operating system can ask the other one whether it is
 * still there, no matter what the database is doing; it only does so after two hours by default.
 *
 * <p>The driver gets this class by its name from {@code application.yml}, together with {@code
 * tcpKeepAlive}, which switches the asking on.
 */
public class KeepAliveSocketFactory extends SocketFactory {

    /** Seconds without a sign of life before the first question. */
    static final int IDLE = 30;
    /** Seconds until the next one, if there was no answer. */
    static final int INTERVAL = 10;
    /** So many unanswered ones end the connection. */
    static final int PROBES = 3;

    @Override
    public Socket createSocket() throws IOException {
        var socket = new Socket();
        try {
            set(socket, ExtendedSocketOptions.TCP_KEEPIDLE, IDLE);
            set(socket, ExtendedSocketOptions.TCP_KEEPINTERVAL, INTERVAL);
            set(socket, ExtendedSocketOptions.TCP_KEEPCOUNT, PROBES);
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    /** Not every operating system knows them. Then its own values apply. */
    private static void set(Socket socket, SocketOption<Integer> option, int value) throws IOException {
        if (socket.supportedOptions().contains(option)) {
            socket.setOption(option, value);
        }
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return connect(new InetSocketAddress(host, port), null);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return connect(new InetSocketAddress(host, port), null);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return connect(new InetSocketAddress(host, port), new InetSocketAddress(localHost, localPort));
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort) throws IOException {
        return connect(new InetSocketAddress(host, port), new InetSocketAddress(localHost, localPort));
    }

    private Socket connect(InetSocketAddress remote, InetSocketAddress local) throws IOException {
        Socket socket = createSocket();
        try {
            if (local != null) {
                socket.bind(local);
            }
            socket.connect(remote);
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }
}
