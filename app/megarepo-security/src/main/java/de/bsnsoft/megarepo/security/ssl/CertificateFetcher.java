package de.bsnsoft.megarepo.security.ssl;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;

/**
 * Asks a server for its certificates, the way MegaRepo would connect to it: through the
 * outbound proxy if there is one. In many companies that proxy opens the encryption, and then
 * its certificate is the one everybody sees, and the one to look at.
 */
final class CertificateFetcher {

    private static final int TIMEOUT_MILLIS = 10_000;
    private static final int MAX_ANSWER_BYTES = 16 * 1024;

    private final OutboundNetwork network;

    CertificateFetcher(OutboundNetwork network) {
        this.network = network;
    }

    X509Certificate[] fetch(String host, int port) throws IOException, GeneralSecurityException {
        try (Socket connection = connect(host, port);
             SSLSocket tls = (SSLSocket) acceptingEverything().getSocketFactory()
                     .createSocket(connection, host, port, true)) {
            tls.setSoTimeout(TIMEOUT_MILLIS);
            tls.startHandshake();
            return Arrays.stream(tls.getSession().getPeerCertificates())
                    .map(X509Certificate.class::cast)
                    .toArray(X509Certificate[]::new);
        }
    }

    private Socket connect(String host, int port) throws IOException {
        OutboundNetwork.Settings settings = network.current();
        OutboundProxy proxy = settings.proxy().filter(candidate -> !candidate.isBypassedFor(host)).orElse(null);
        var socket = new Socket();
        try {
            socket.setSoTimeout(TIMEOUT_MILLIS);
            if (proxy == null) {
                socket.connect(new InetSocketAddress(settings.addresses().resolve(host)[0], port), TIMEOUT_MILLIS);
            } else {
                settings.addresses().requireAllowedName(host);
                socket.connect(new InetSocketAddress(proxy.host(), proxy.port()), TIMEOUT_MILLIS);
                openTunnel(socket, proxy, host + ":" + port);
            }
            return socket;
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    private static void openTunnel(Socket socket, OutboundProxy proxy, String target) throws IOException {
        if (!target.matches("[\\w.:\\[\\]-]+")) {
            throw new IOException("Not a host name"); // It becomes part of a request.
        }
        var request = new StringBuilder("CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n");
        if (proxy.hasLogin()) {
            String login = proxy.username() + ":" + proxy.password();
            var charset = StandardCharsets.ISO_8859_1.newEncoder().canEncode(login)
                    ? StandardCharsets.ISO_8859_1
                    : StandardCharsets.UTF_8;
            request.append("Proxy-Authorization: Basic ")
                    .append(Base64.getEncoder().encodeToString(login.getBytes(charset)))
                    .append("\r\n");
        }
        socket.getOutputStream().write(request.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII));

        String status = readHead(socket.getInputStream()).lines().findFirst().orElse("");
        if (!status.matches("HTTP/1\\.\\d 2\\d\\d.*")) {
            throw new IOException("The HTTP proxy %s:%d refused the connection: %s"
                    .formatted(proxy.host(), proxy.port(), status));
        }
    }

    /** Byte by byte: what follows the head belongs to the TLS connection. */
    private static String readHead(InputStream in) throws IOException {
        var head = new ByteArrayOutputStream();
        while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
            int next = in.read();
            if (next < 0 || head.size() > MAX_ANSWER_BYTES) {
                throw new IOException("The HTTP proxy did not answer the request for a connection");
            }
            head.write(next);
        }
        return head.toString(StandardCharsets.ISO_8859_1);
    }

    /** For looking at certificates only. Nothing is sent over the connection. */
    private static SSLContext acceptingEverything() throws GeneralSecurityException {
        var context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[] {
            new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {}

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {}

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }
        }, null);
        return context;
    }
}
