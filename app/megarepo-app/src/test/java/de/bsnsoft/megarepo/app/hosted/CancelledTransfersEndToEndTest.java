package de.bsnsoft.megarepo.app.hosted;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Somebody cancels a build: the connection ends in the middle of a request. */
@ExtendWith(OutputCaptureExtension.class)
class CancelledTransfersEndToEndTest extends HostedRepositoryTestBase {

    private static final String HUNG_UP = "The client has closed the connection before the end of the transfer";

    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("a cancelled upload leaves nothing behind, and is no error of the server")
    void upload(CapturedOutput output) throws Exception {
        double failures = requests("PUT", "5");
        double refused = requests("PUT", "4");

        sendHalf("PUT", "/repository/raw-hosted/cancelled.bin", 200_000);

        await().untilAsserted(() -> assertThat(requests("PUT", "4") - refused).isEqualTo(1));
        assertThat(requests("PUT", "5") - failures).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assets WHERE path = 'cancelled.bin'", Long.class)).isZero();
        assertThat(output).contains(HUNG_UP).doesNotContain("Unhandled exception");
    }

    @Test
    @DisplayName("neither is a cancelled download")
    void download(CapturedOutput output) throws Exception {
        put("/repository/raw-hosted/large.bin", new byte[20_000_000]);
        double failures = requests("GET", "5");
        double answered = requests("GET", "2");

        readALittle("/repository/raw-hosted/large.bin");

        await().untilAsserted(() -> assertThat(requests("GET", "2") - answered).isEqualTo(1));
        assertThat(requests("GET", "5") - failures).isZero();
        await().untilAsserted(() -> assertThat(output).contains(HUNG_UP));
        assertThat(output).doesNotContain("Unhandled exception");
    }

    /** @param status the first digit */
    private double requests(String method, String status) {
        return get("/actuator/prometheus").body().lines()
                .filter(line -> line.startsWith("http_server_requests_seconds_count{")
                        && line.contains("method=\"" + method + "\"")
                        && line.contains("status=\"" + status)
                        && line.contains("uri=\"/repository/{repoName}"))
                .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' '))))
                .sum();
    }
}
