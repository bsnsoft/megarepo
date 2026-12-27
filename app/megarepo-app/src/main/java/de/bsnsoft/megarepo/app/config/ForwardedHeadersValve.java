package de.bsnsoft.megarepo.app.config;

import com.google.common.net.InetAddresses;
import de.bsnsoft.megarepo.repository.network.NetworkSettingsService;
import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.tomcat.util.http.MimeHeaders;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * The one place that reads {@code X-Forwarded-*} headers. From a trusted reverse proxy they
 * become part of the request, so {@code getRemoteAddr()}, {@code getScheme()},
 * {@code getServerName()} and {@code getServerPort()} tell how the client has reached MegaRepo.
 * From anybody else they are removed, before any other code can believe them.
 *
 * <p>The valve Tomcat has for this trusts every private address. In a company network that is
 * everybody.
 */
final class ForwardedHeadersValve extends ValveBase {

    private static final String FOR = "X-Forwarded-For";
    private static final String PROTO = "X-Forwarded-Proto";
    private static final String HOST = "X-Forwarded-Host";
    private static final String PORT = "X-Forwarded-Port";
    /** Nothing here reads these, and nothing should come to. */
    private static final List<String> OTHERS = List.of(
            "Forwarded", "X-Real-IP", "X-Forwarded-Prefix", "X-Forwarded-Ssl", "X-Forwarded-Server");

    private final Supplier<NetworkSettingsService> settings;

    ForwardedHeadersValve(Supplier<NetworkSettingsService> settings) {
        super(true);
        this.settings = settings;
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        MimeHeaders headers = request.getCoyoteRequest().getMimeHeaders();
        OTHERS.forEach(headers::removeHeader);
        boolean asReverseProxy = headers.getHeader(PROTO) != null || headers.getHeader(HOST) != null;
        if (!asReverseProxy && headers.getHeader(FOR) == null && headers.getHeader(PORT) == null) {
            getNext().invoke(request, response);
            return;
        }

        InetAddress peer = address(request.getRemoteAddr());
        if (peer == null || !settings.get().isTrustedProxy(peer, asReverseProxy)) {
            List.of(FOR, PROTO, HOST, PORT).forEach(headers::removeHeader);
            getNext().invoke(request, response);
            return;
        }

        var before = new Object() {
            final String remoteAddress = request.getRemoteAddr();
            final String remoteHost = request.getRemoteHost();
            final String scheme = request.getScheme();
            final String serverName = request.getServerName();
            final int serverPort = request.getServerPort();
            final boolean secure = request.isSecure();
        };
        applyClient(request, headers, peer);
        applyAddress(request, headers);
        try {
            getNext().invoke(request, response);
        } finally {
            if (!request.isAsync()) {
                request.setRemoteAddr(before.remoteAddress);
                request.setRemoteHost(before.remoteHost);
                request.setSecure(before.secure);
                request.getCoyoteRequest().scheme().setString(before.scheme);
                request.getCoyoteRequest().serverName().setString(before.serverName);
                request.setServerPort(before.serverPort);
            }
        }
    }

    /**
     * Every proxy appends the address it was called from, so the list is read from the end. What
     * stands before the first address that is not a proxy was written by the client.
     */
    private void applyClient(Request request, MimeHeaders headers, InetAddress peer) {
        InetAddress client = peer;
        for (String entry : valuesFromTheEnd(headers)) {
            InetAddress address = address(entry);
            if (address == null) {
                break;
            }
            client = address;
            if (!settings.get().isListedProxy(address)) {
                break;
            }
        }
        String text = InetAddresses.toAddrString(client);
        request.setRemoteAddr(text);
        request.setRemoteHost(text);
        headers.removeHeader(FOR);
        headers.setValue(FOR).setString(text);
    }

    private static void applyAddress(Request request, MimeHeaders headers) {
        String scheme = first(headers.getHeader(PROTO));
        if ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme)) {
            boolean secure = "https".equalsIgnoreCase(scheme);
            request.setSecure(secure);
            request.getCoyoteRequest().scheme().setString(secure ? "https" : "http");
            headers.setValue(PROTO).setString(secure ? "https" : "http");
        } else {
            headers.removeHeader(PROTO);
        }

        // Without a port in the address, it is the usual one of the scheme.
        String hostHeader = headers.getHeader("Host");
        int port = hostHeader == null ? -1 : portIn(hostHeader);
        String host = first(headers.getHeader(HOST));
        if (host != null && host.matches("[\\w.-]+(:\\d{1,5})?|\\[[0-9A-Fa-f:.]+](:\\d{1,5})?")) {
            port = portIn(host);
            request.getCoyoteRequest().serverName().setString(port < 0 ? host : host.substring(0, host.lastIndexOf(':')));
            headers.setValue(HOST).setString(host);
        } else {
            headers.removeHeader(HOST);
        }
        String forwardedPort = first(headers.getHeader(PORT));
        if (forwardedPort != null && forwardedPort.matches("\\d{1,5}")) {
            port = Integer.parseInt(forwardedPort);
        }
        request.setServerPort(port > 0 ? port : "https".equals(request.getScheme()) ? 443 : 80);
    }

    private static List<String> valuesFromTheEnd(MimeHeaders headers) {
        var values = new ArrayList<String>();
        for (var lines = headers.values(FOR); lines.hasMoreElements(); ) {
            Collections.addAll(values, lines.nextElement().split(","));
        }
        Collections.reverse(values);
        return values;
    }

    private static String first(String header) {
        return header == null ? null : header.split(",", 2)[0].trim();
    }

    private static int portIn(String host) {
        int colon = host.lastIndexOf(':');
        return colon > host.lastIndexOf(']') && host.substring(colon + 1).matches("\\d{1,5}")
                ? Integer.parseInt(host.substring(colon + 1))
                : -1;
    }

    /** Some proxies add the port. @return {@code null} for anything that is not an address */
    private static InetAddress address(String entry) {
        String text = entry == null ? "" : entry.trim();
        if (text.startsWith("[")) {
            text = text.substring(1).replaceFirst("].*", "");
        } else if (text.matches("[\\d.]+:\\d+")) {
            text = text.substring(0, text.indexOf(':'));
        }
        text = text.replaceFirst("%.*", "");
        return InetAddresses.isInetAddress(text) ? InetAddresses.forString(text) : null;
    }
}
