package de.bsnsoft.megarepo.app.hosted;

import de.bsnsoft.megarepo.security.auth.RefusedUploadValve;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What build tools make of an error. The requests are recorded from the tools, see
 * {@code test-projects/clients}, which runs the tools themselves.
 */
class ClientErrorsEndToEndTest extends HostedRepositoryTestBase {

    /** {@code Accept} of Maven 3.10.3 and 4.0.0-rc-7. */
    private static final String MAVEN = "application/problem+json,*/*";

    @ParameterizedTest
    @ValueSource(strings = {"HOSTED", "GROUP"})
    @DisplayName("a file that is not there is no problem report to Maven, which would give up deploying")
    void missingFileForMaven(String type) {
        String name = "errors-m2-" + type.toLowerCase();
        createHosted(name + "-member", "maven2", Map.of());
        createRepository(name, "maven2", type,
                type.equals("GROUP") ? Map.of("group", Map.of("memberNames", List.of(name + "-member"))) : Map.of());

        for (String path : new String[] {"org/acme/new/maven-metadata.xml", ".meta/prefixes.txt"}) {
            Response missing = get("/repository/" + name + "/" + path, "Accept", MAVEN);

            assertThat(missing.status()).isEqualTo(404);
            assertThat(missing.contentType()).as(path).isEqualTo("application/json");
        }
    }

    @Test
    @DisplayName("a 401 says whether the login is wrong or missing")
    void loginRefused() throws Exception {
        createHosted("errors-login", "raw", Map.of());

        HttpResponse<String> wrong = putAs("errors-login/file", "Authorization", basic("admin", "wrong"));
        HttpResponse<String> missing = putAs("errors-login/file", "Accept", MAVEN);

        for (HttpResponse<String> refusal : List.of(wrong, missing)) {
            assertThat(refusal.statusCode()).isEqualTo(401);
            assertThat(refusal.headers().firstValue("WWW-Authenticate")).contains("Basic realm=\"MegaRepo\"");
            assertThat(refusal.headers().firstValue("Content-Type")).contains("application/problem+json");
        }
        assertThat(wrong.body()).contains("\"detail\":\"The user name or password is wrong", "\"code\":\"UNAUTHORIZED\"");
        assertThat(missing.body()).contains("\"detail\":\"This needs a login, and the request contains none\"");
    }

    /** Docker prints the whole body if it has any other type. */
    @Test
    @DisplayName("Docker gets application/json")
    void dockerErrorType() throws Exception {
        createHosted("errors-docker", "docker", Map.of());

        var refusal = putAs("errors-docker/v2/app/manifests/1.0", "Authorization", basic("admin", "wrong"));

        assertThat(refusal.statusCode()).isEqualTo(401);
        assertThat(refusal.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(refusal.body()).contains("\"errors\":[{");
    }

    /** dotnet prints no body. Without this header, "409 (Conflict)" was all there was to see. */
    @Test
    @DisplayName("NuGet clients are told the reason in the one place where they look")
    void nugetWarning() throws Exception {
        createHosted("errors-nuget", "nuget", Map.of());
        String push = "errors-nuget/api/v2/package/";
        assertThat(putAs(push, nupkg("Errors.Demo", "1.0.0"), "Authorization", authorization()).statusCode()).isEqualTo(201);

        assertThat(putAs(push, nupkg("Errors.Demo", "1.0.0"), "Authorization", authorization()))
                .satisfies(warns(409, "Package Errors.Demo 1.0.0 already exists in repository errors-nuget"));
        assertThat(putAs(push, "no package".getBytes(), "Authorization", authorization()))
                .satisfies(warns(400, "Invalid NuGet package"));
        assertThat(putAs(push, nupkg("Errors.Demo", "2.0.0"), "X-NuGet-ApiKey", "expired", "X-NuGet-Session-Id", "1"))
                .satisfies(warns(401, "The token is no longer valid"));
        createRepository("errors-nuget-all", "nuget", "GROUP",
                Map.of("group", Map.of("memberNames", List.of("errors-nuget"))));
        assertThat(putAs("errors-nuget-all/api/v2/package/", nupkg("Errors.Demo", "2.0.0"), "Authorization", authorization()))
                .satisfies(warns(405, "Group repository 'errors-nuget-all' has no writable member"));
        assertThat(putAs("errors-login/file", "Authorization", basic("admin", "wrong")).headers().map())
                .as("others").doesNotContainKey("X-NuGet-Warning");
    }

    /** They send the whole file before they look for an answer; Maven does so after it has asked. */
    @ParameterizedTest
    @ValueSource(strings = {"", "Expect: 100-continue\r\n"})
    @DisplayName("the reason also reaches a client that is still sending a large file")
    void refusedWhileSending(String asksFirst) throws Exception {
        String repository = "errors-large" + asksFirst.length();
        createHosted(repository, "raw", Map.of());
        byte[] part = new byte[1 << 20];
        int parts = 30;

        try (var connection = new Socket("localhost", URI.create(url("/")).getPort())) {
            connection.setSoTimeout(30_000);
            var in = connection.getInputStream();
            var out = connection.getOutputStream();
            out.write(("PUT /repository/" + repository + "/file HTTP/1.1\r\nHost: localhost\r\nContent-Length: "
                    + parts * part.length + "\r\nAuthorization: " + basic("admin", "wrong") + "\r\n"
                    + asksFirst + "\r\n").getBytes());
            if (!asksFirst.isEmpty()) {
                assertThat(new String(in.readNBytes("HTTP/1.1 100 \r\n\r\n".length()))).startsWith("HTTP/1.1 100");
            }
            for (int i = 0; i < parts; i++) {
                out.write(part);
            }
            assertThat(new String(in.readNBytes("HTTP/1.1 401".length()))).isEqualTo("HTTP/1.1 401");
        }
    }

    /** What it does is in {@code ClientRefusalTest}; the limit is too long to wait for it here. */
    @Test
    @DisplayName("a refused client that sends without an end is hung up on")
    void refusedUploadsEnd(@Autowired WebServerApplicationContext context) {
        var tomcat = ((TomcatWebServer) context.getWebServer()).getTomcat();

        assertThat(tomcat.getEngine().getPipeline().getValves()).hasAtLeastOneElementOfType(RefusedUploadValve.class);
    }

    private static Consumer<HttpResponse<String>> warns(int status, String reason) {
        return response -> {
            assertThat(response.statusCode()).isEqualTo(status);
            assertThat(response.headers().firstValue("X-NuGet-Warning").orElse("")).startsWith(reason);
        };
    }

    private HttpResponse<String> putAs(String path, String... headers) throws Exception {
        return putAs(path, "content".getBytes(), headers);
    }

    /** Unlike the requests of the base class, without the login of the administrator. */
    private HttpResponse<String> putAs(String path, byte[] body, String... headers) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(url("/repository/" + path)))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).headers(headers).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes());
    }
}
