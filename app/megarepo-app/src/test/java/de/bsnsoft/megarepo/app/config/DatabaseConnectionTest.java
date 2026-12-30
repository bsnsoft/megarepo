package de.bsnsoft.megarepo.app.config;

import com.zaxxer.hikari.HikariDataSource;
import de.bsnsoft.megarepo.app.hosted.HostedRepositoryTestBase;
import de.bsnsoft.megarepo.database.config.KeepAliveSocketFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseConnectionTest extends HostedRepositoryTestBase {

    @Autowired private DataSource dataSource;

    @Test
    @DisplayName("the pool gives the driver what it needs to notice that the database is gone")
    void keepAlive() throws SQLException {
        var properties = dataSource.unwrap(HikariDataSource.class).getDataSourceProperties();

        assertThat(properties).containsEntry("tcpKeepAlive", "true")
                .containsEntry("socketFactory", KeepAliveSocketFactory.class.getName());
    }
}
