package de.bsnsoft.megarepo.security.ssl;

import de.bsnsoft.megarepo.core.network.AddressPolicy;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.core.network.OutboundProxy;
import de.bsnsoft.megarepo.database.entity.LdapServerEntity;
import de.bsnsoft.megarepo.database.entity.SslCertificateEntity;
import de.bsnsoft.megarepo.database.repository.LdapServerJpaRepository;
import de.bsnsoft.megarepo.database.repository.SslCertificateJpaRepository;
import de.bsnsoft.megarepo.security.ldap.LdapAuthenticationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What a certificate in the list does, with a server that has one of the company. */
@Timeout(60)
class AddedCertificatesTest {

    private static final String PASSWORD = "changeit";

    @TempDir
    private static Path directory;

    private static KeyStore valid;
    private static KeyStore expired;

    private final List<String> trusted = new CopyOnWriteArrayList<>();
    private final OutboundNetwork network = new OutboundNetwork() {
        @Override
        public synchronized void trust(Collection<X509Certificate> certificates) {
            super.trust(certificates);
            trusted.clear();
            certificates.forEach(certificate -> trusted.add(certificate.getSubjectX500Principal().getName()));
        }
    };
    private final List<SslCertificateEntity> rows = new CopyOnWriteArrayList<>();
    private final SslCertificateJpaRepository repository = mock(SslCertificateJpaRepository.class);
    private final SslCertificateService service = new SslCertificateService(repository, network);
    private final List<AutoCloseable> servers = new ArrayList<>();
    private SSLServerSocket server;

    @BeforeAll
    static void createCertificates() throws Exception {
        valid = create("valid", "-validity", "2");
        expired = create("expired", "-startdate", "-10d", "-validity", "3");
    }

    private static KeyStore create(String name, String... validity) throws Exception {
        Path file = directory.resolve(name + ".p12");
        var command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "own", "-keyalg", "EC", "-dname", "CN=" + name, "-ext", "san=dns:localhost",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", PASSWORD));
        command.addAll(List.of(validity));
        Process keytool = new ProcessBuilder(command)
                .redirectErrorStream(true).redirectOutput(directory.resolve(name + ".log").toFile()).start();
        assertThat(keytool.waitFor()).isZero();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, PASSWORD.toCharArray());
        }
        return store;
    }

    @BeforeEach
    void startServer() throws Exception {
        when(repository.findAll()).thenAnswer(call -> List.copyOf(rows));
        when(repository.save(any())).thenAnswer(call -> {
            SslCertificateEntity row = call.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID());
                rows.add(row);
            }
            return row;
        });
        when(repository.findById(any())).thenAnswer(call -> row(call.getArgument(0)));
        when(repository.existsById(any())).thenAnswer(call -> row(call.getArgument(0)).isPresent());
        when(repository.findByFingerprint(any())).thenAnswer(call -> rows.stream()
                .filter(row -> row.getFingerprint().equals(call.getArgument(0))).findFirst());
        doAnswer(call -> rows.removeIf(row -> row.getId().equals(call.getArgument(0))))
                .when(repository).deleteById(any());

        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(valid, PASSWORD.toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), null, null);
        server = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket(0, 10, InetAddress.getLoopbackAddress());
        serve(server, AddedCertificatesTest::acceptEveryBind);
    }

    private Optional<SslCertificateEntity> row(UUID id) {
        return rows.stream().filter(row -> row.getId().equals(id)).findFirst();
    }

    @AfterEach
    void stopServers() throws Exception {
        for (AutoCloseable running : servers) {
            running.close();
        }
    }

    // ---- What counts ----

    @Test
    @DisplayName("a certificate counts as soon as it is added, and no longer once it is deleted")
    void addAndDelete() throws Exception {
        service.refresh();
        assertThat(isTrusted()).isFalse();

        SslCertificateEntity added = service.addCertificateFromPem(pem(valid));
        assertThat(isTrusted()).isTrue();

        service.deleteCertificate(added.getId());
        assertThat(isTrusted()).isFalse();
    }

    @Test
    @DisplayName("a certificate from before the update has to be trusted by somebody")
    void untrusted() throws Exception {
        SslCertificateEntity old = service.addCertificateFromPem(pem(valid));
        old.setTrusted(false);
        service.refresh();
        assertThat(isTrusted()).isFalse();

        service.setTrusted(old.getId(), true);
        assertThat(isTrusted()).isTrue();

        service.setTrusted(old.getId(), false);
        assertThat(isTrusted()).isFalse();
        // To add it once more is to say that it is wanted.
        assertThat(service.addCertificateFromPem(pem(valid)).getId()).isEqualTo(old.getId());
        assertThat(isTrusted()).isTrue();
        assertThatThrownBy(() -> service.addCertificateFromPem(pem(valid))).hasMessageContaining("already exists");
    }

    @Test
    @DisplayName("neither an expired nor an unreadable certificate gets in the way of the others")
    void unusable() throws Exception {
        service.addCertificateFromPem(pem(expired));
        var broken = new SslCertificateEntity();
        broken.setFingerprint("broken");
        broken.setPem("not a certificate");
        broken.setTrusted(true);
        repository.save(broken);
        service.addCertificateFromPem(pem(valid));

        assertThat(isTrusted()).isTrue();
        assertThat(trusted).containsExactly("CN=valid");
    }

    // ---- LDAP ----

    @Test
    @DisplayName("LDAP over TLS accepts an added certificate, without a restart")
    void ldap() {
        var ldap = new LdapAuthenticationService(mock(LdapServerJpaRepository.class), network);
        var directoryServer = new LdapServerEntity();
        directoryServer.setProtocol("ldaps");
        directoryServer.setHostname("localhost");
        directoryServer.setPort(server.getLocalPort());
        directoryServer.setSearchBase("dc=example,dc=com");
        directoryServer.setAuthScheme("simple");
        directoryServer.setAuthUsername("cn=reader");
        directoryServer.setAuthPassword("password");

        assertThat(ldap.verify(directoryServer).message()).contains("certification path");
        service.addCertificateFromPem(pem(valid));
        // The login is all that the server here can answer.
        assertThat(ldap.verify(directoryServer).message()).startsWith("Cannot search for users");
    }

    // ---- Looking at certificates ----

    @Test
    @DisplayName("the certificate of a server can be looked at through the proxy, with its login")
    void fetchThroughProxy() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var proxy = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        serve(proxy, client -> {
            requests.add(readHead(client.getInputStream()));
            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            try (var target = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
                Thread.ofVirtual().start(() -> copy(target, client));
                client.getInputStream().transferTo(target.getOutputStream());
            }
        });
        network.useProxy(new OutboundProxy("127.0.0.1", proxy.getLocalPort(), "corp", "password", List.of()));

        List<SslCertificateEntity> found = service.fetchCertificatesFromHost("registry.corp.example", 443);

        assertThat(found).extracting(SslCertificateEntity::getSubjectCn).containsExactly("valid");
        assertThat(requests).singleElement().asString()
                .startsWith("CONNECT registry.corp.example:443 HTTP/1.1")
                .contains("Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("corp:password".getBytes()));
    }

    @Test
    @DisplayName("this machine cannot be looked at")
    void fetchFromForbiddenAddress() {
        assertThatThrownBy(() -> service.fetchCertificatesFromHost("localhost", server.getLocalPort()))
                .isInstanceOf(IllegalArgumentException.class);
        network.useAddresses(AddressPolicy.unrestricted(), Set.of());
        assertThat(service.fetchCertificatesFromHost("localhost", server.getLocalPort()))
                .singleElement().returns(false, SslCertificateEntity::isTrusted);
        service.addCertificateFromPem(pem(valid));
        assertThat(service.fetchCertificatesFromHost("localhost", server.getLocalPort()))
                .singleElement().returns(true, SslCertificateEntity::isTrusted);
    }

    // ---- Helpers ----

    private boolean isTrusted() throws IOException {
        try (var socket = (SSLSocket) network.current().sslContext().getSocketFactory()
                .createSocket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
            socket.startHandshake();
            return true;
        } catch (SSLHandshakeException e) {
            return false;
        }
    }

    private static String pem(KeyStore store) {
        try {
            return "-----BEGIN CERTIFICATE-----\n"
                    + Base64.getMimeEncoder().encodeToString(store.getCertificate("own").getEncoded())
                    + "\n-----END CERTIFICATE-----";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Conversation {
        void with(Socket client) throws IOException;
    }

    private void serve(ServerSocket listener, Conversation conversation) {
        servers.add(listener);
        Thread.ofVirtual().start(() -> {
            while (!listener.isClosed()) {
                try {
                    Socket client = listener.accept();
                    Thread.ofVirtual().start(() -> {
                        try (client) {
                            conversation.with(client);
                        } catch (IOException e) {
                            // The client did not like the certificate, or is done.
                        }
                    });
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    /** Just enough LDAP: every message with an id gets a "success" for a bind. */
    private static void acceptEveryBind(Socket client) throws IOException {
        InputStream in = client.getInputStream();
        while (in.read() == 0x30) {
            byte[] message = in.readNBytes(in.read());
            byte id = message[2];
            client.getOutputStream().write(new byte[] {0x30, 12, 2, 1, id, 0x61, 7, 10, 1, 0, 4, 0, 4, 0});
            client.getOutputStream().flush();
        }
    }

    private static void copy(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException e) {
            // Closed.
        }
    }

    private static String readHead(InputStream in) throws IOException {
        var head = new ByteArrayOutputStream();
        while (!head.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            head.write(in.read());
        }
        return head.toString(StandardCharsets.US_ASCII);
    }
}
