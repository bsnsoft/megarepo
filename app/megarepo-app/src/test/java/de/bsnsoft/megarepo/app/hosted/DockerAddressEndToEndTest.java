package de.bsnsoft.megarepo.app.hosted;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** The same request at the two addresses a Docker repository has. */
class DockerAddressEndToEndTest extends HostedRepositoryTestBase {

    @Test
    @DisplayName("an upload goes on below the address where it has begun")
    void uploadLocation() throws Exception {
        assertThat(startUpload("/v2/")).startsWith("/v2/team/app/blobs/uploads/");
        assertThat(startUpload("/repository/docker-hosted/v2/"))
                .startsWith("/repository/docker-hosted/v2/team/app/blobs/uploads/");
    }

    private String startUpload(String registry) throws Exception {
        HttpResponse<Void> started = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(url(registry + "team/app/blobs/uploads/")))
                        .POST(HttpRequest.BodyPublishers.noBody()).header("Authorization", authorization()).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(started.statusCode()).isEqualTo(202);
        String location = started.headers().firstValue("Location").orElseThrow();
        assertThat(get(location).status()).as("the upload is there").isEqualTo(204);
        return location;
    }
}
