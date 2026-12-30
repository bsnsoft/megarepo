package de.bsnsoft.megarepo.database.config;

import de.bsnsoft.megarepo.database.PostgresTestSupport;
import jdk.net.ExtendedSocketOptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.Socket;
import java.net.StandardSocketOptions;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

class KeepAliveSocketFactoryTest {

    private static final List<Socket> CREATED = new ArrayList<>();

    /** Created by the driver, like the real one. */
    public static class Watched extends KeepAliveSocketFactory {
        @Override
        public Socket createSocket() throws IOException {
            Socket socket = super.createSocket();
            CREATED.add(socket);
            return socket;
        }
    }

    @Test
    @DisplayName("a connection to the database asks for signs of life after half a minute")
    void connection() throws Exception {
        var properties = new Properties();
        properties.setProperty("user", PostgresTestSupport.USERNAME);
        properties.setProperty("password", PostgresTestSupport.PASSWORD);
        properties.setProperty("tcpKeepAlive", "true");
        properties.setProperty("socketFactory", Watched.class.getName());

        try (var connection = DriverManager.getConnection(PostgresTestSupport.freshDatabase("keep_alive"), properties)) {
            assertThat(connection.isValid(5)).isTrue();
            Socket socket = CREATED.getLast();
            assertThat(socket.getOption(StandardSocketOptions.SO_KEEPALIVE)).isTrue();
            assumeThat(socket.supportedOptions()).contains(ExtendedSocketOptions.TCP_KEEPIDLE);
            assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPIDLE)).isEqualTo(30);
            assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPINTERVAL)).isEqualTo(10);
            assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPCOUNT)).isEqualTo(3);
        }
    }
}
