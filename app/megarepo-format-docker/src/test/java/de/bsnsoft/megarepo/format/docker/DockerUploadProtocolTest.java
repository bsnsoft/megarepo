package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.repository.RepositoryRouter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The answers of the OCI Distribution Specification that clients depend on. */
class DockerUploadProtocolTest extends DockerRegistryTest {

    private static final String UPLOADS = "v2/app/blobs/uploads/";

    @Test
    @DisplayName("start, chunks, completion: 202, 202, 201 (helm and oras stop at anything else)")
    void uploadInChunks() {
        EmptyResponse started = (EmptyResponse) request("POST", UPLOADS);
        assertThat(started.statusCode()).isEqualTo(202);
        String location = locationOf(started);

        FormatResponse chunk = request("PATCH", location, bytes("hello "), Map.of("Content-Range", "0-5"));
        assertThat(status(chunk)).isEqualTo(202);
        assertThat(((EmptyResponse) chunk).headers()).containsEntry("Range", "0-5");

        EmptyResponse progress = (EmptyResponse) request("GET", location);
        assertThat(progress.statusCode()).isEqualTo(204);
        assertThat(progress.headers()).containsEntry("Range", "0-5");

        String digest = digest(bytes("hello world"));
        FormatResponse completed =
                request("PUT", location + "?digest=" + digest, bytes("world"), Map.of("Content-Range", "6-10"));
        assertThat(status(completed)).isEqualTo(201);
        assertThat(((CreatedResponse) completed).headers())
                .containsEntry("Location", "/repository/docker-hosted/v2/app/blobs/" + digest)
                .containsEntry("Docker-Content-Digest", digest);
        assertThat(content(request("GET", "v2/app/blobs/" + digest))).isEqualTo(bytes("hello world"));

        assertThat(errorCode(request("GET", location))).isEqualTo("BLOB_UPLOAD_UNKNOWN");
    }

    /**
     * With its older image store (overlay2), Docker 29.10.2 sends its login only to addresses below
     * the /v2/ that has asked for it. An upload that went on at /repository/ failed with 401.
     */
    @Test
    @DisplayName("a client that has come to /v2/ is not sent anywhere else")
    void uploadAtTheRoot() {
        Map<String, Object> atRoot = Map.of(RepositoryRouter.ADDRESSED_AT_ROOT, true);
        String digest = digest(bytes("layer"));

        EmptyResponse started = (EmptyResponse) request("POST", UPLOADS, bytes(""), Map.of(), atRoot);
        String location = started.headers().get("Location");
        assertThat(location).startsWith("/v2/app/blobs/uploads/");
        var completed = (CreatedResponse) request(
                "PUT", location.substring(1) + "?digest=" + digest, bytes("layer"), Map.of(), atRoot);
        assertThat(completed.headers()).containsEntry("Location", "/v2/app/blobs/" + digest);

        pushImage("app", "1", "config", "layer");
        pushImage("app", "2", "config", "layer");
        var tags = (ContentResponse) request("GET", "v2/app/tags/list?n=1", bytes(""), Map.of(), atRoot);
        assertThat(tags.headers()).containsEntry("Link", "</v2/app/tags/list?n=1&last=1>; rel=\"next\"");
    }

    @Test
    @DisplayName("a chunk that leaves a gap is refused with 416 and the position to continue at")
    void chunkOutOfOrder() {
        String location = locationOf(request("POST", UPLOADS));
        request("PATCH", location, bytes("hello"), Map.of());

        FormatResponse refused = request("PATCH", location, bytes("x"), Map.of("Content-Range", "9-9"));

        assertThat(status(refused)).isEqualTo(416);
        assertThat(((ErrorResponseWithHeaders) refused).headers())
                .containsEntry("Range", "0-4")
                .containsKey("Location");
    }

    @Test
    @DisplayName("a chunk that breaks off is dropped, so the client can send it again")
    void brokenChunk() throws IOException {
        var upload = uploads.start(hosted.id(), "app");
        upload.append(new ByteArrayInputStream(bytes("hello ")), Optional.empty());

        assertThatThrownBy(() -> upload.append(breaksOffAfter("wor"), Optional.of(6L))).isInstanceOf(IOException.class);

        assertThat(upload.length()).isEqualTo(6);
        assertThat(upload.append(new ByteArrayInputStream(bytes("world")), Optional.of(6L))).isTrue();
        assertThat(Files.readString(upload.file())).isEqualTo("hello world");
        uploads.discard(upload);
    }

    @Test
    @DisplayName("an upload can be cancelled, and unknown ones are a 404")
    void cancel() {
        String location = locationOf(request("POST", UPLOADS));

        assertThat(status(request("DELETE", location))).isEqualTo(204);
        assertThat(errorCode(request("PATCH", location))).isEqualTo("BLOB_UPLOAD_UNKNOWN");
        assertThat(status(request("PUT", location + "?digest=" + digest(bytes(""))))).isEqualTo(404);
        assertThat(status(request("DELETE", location))).isEqualTo(404);
    }

    @Test
    @DisplayName("content that does not match its digest is refused")
    void wrongDigest() {
        String wrong = digest(bytes("something else"));
        assertThat(errorCode(request("POST", UPLOADS + "?digest=" + wrong, bytes("blob"), Map.of())))
                .isEqualTo("DIGEST_INVALID");
        assertThat(errorCode(request("POST", UPLOADS + "?digest=sha256:abc", bytes("blob"), Map.of())))
                .isEqualTo("DIGEST_INVALID");
        pushImage("app", "1.0", "config", "layer");
        assertThat(errorCode(pushManifest("app", wrong, image(bytes("config"), bytes("layer")))))
                .isEqualTo("DIGEST_INVALID");
        assertThat(paths()).noneMatch(path -> path.contains(wrong));
    }

    @Test
    @DisplayName("a manifest is refused if it is none, or if its layers are missing")
    void invalidManifests() {
        assertThat(errorCode(request("PUT", "v2/app/manifests/1", bytes("<html>"), Map.of("Content-Type", MANIFEST))))
                .isEqualTo("MANIFEST_INVALID");

        pushBlob("app", bytes("config"));
        FormatResponse incomplete = pushManifest("app", "1", image(bytes("config"), bytes("missing layer")));
        assertThat(status(incomplete)).isEqualTo(400);
        assertThat(errorCode(incomplete)).isEqualTo("MANIFEST_BLOB_UNKNOWN");
        assertThat(paths()).noneMatch(path -> path.contains("/manifests/"));
        assertConsistent();
    }

    @Test
    @DisplayName("layers with an address of their own need not be in the registry")
    void foreignLayers() {
        pushBlob("app", bytes("config"));
        Map<String, Object> manifest = image(bytes("config"));
        Map<String, Object> foreign = descriptor("application/vnd.docker.image.rootfs.foreign.diff.tar.gzip", bytes("windows"));
        foreign.put("urls", List.of("https://mcr.microsoft.com/layer"));
        manifest.put("layers", List.of(foreign));

        assertThat(status(pushManifest("app", "1", manifest))).isEqualTo(201);
    }

    @Test
    @DisplayName("tags come in ASCII order and page by page")
    void tagsInPages() {
        for (String tag : List.of("b", "a", "B", "1.10", "1.9")) {
            pushImage("app", tag, "config", "layer");
        }

        assertThat(list("v2/app/tags/list")).isEqualTo("{\"name\":\"app\",\"tags\":[\"1.10\",\"1.9\",\"B\",\"a\",\"b\"]}");

        ContentResponse first = (ContentResponse) request("GET", "v2/app/tags/list?n=2");
        assertThat(body(first)).contains("[\"1.10\",\"1.9\"]");
        assertThat(first.headers())
                .containsEntry("Link", "</repository/docker-hosted/v2/app/tags/list?n=2&last=1.9>; rel=\"next\"");
        ContentResponse last = (ContentResponse) request("GET", "v2/app/tags/list?n=3&last=1.9");
        assertThat(body(last)).contains("[\"B\",\"a\",\"b\"]");
        assertThat(last.headers()).doesNotContainKey("Link");
        assertThat(list("v2/app/tags/list?n=0")).contains("\"tags\":[]");
        assertThat(errorCode(request("GET", "v2/app/tags/list?n=many"))).isEqualTo("PAGINATION_NUMBER_INVALID");
        assertThat(errorCode(request("GET", "v2/unknown/tags/list"))).isEqualTo("NAME_UNKNOWN");
    }

    @Test
    @DisplayName("the catalog lists images page by page")
    void catalog() {
        for (String image : List.of("team/app", "app", "zoo")) {
            pushImage(image, "1", "config", "layer");
        }

        assertThat(list("v2/_catalog")).isEqualTo("{\"repositories\":[\"app\",\"team/app\",\"zoo\"]}");
        ContentResponse page = (ContentResponse) request("GET", "v2/_catalog?n=2");
        assertThat(body(page)).contains("[\"app\",\"team/app\"]");
        assertThat(page.headers())
                .containsEntry("Link", "</repository/docker-hosted/v2/_catalog?n=2&last=team%2Fapp>; rel=\"next\"");
    }

    @Test
    @DisplayName("what is not there is a 404 with the code of the specification")
    void notFound() {
        String unknown = digest(bytes("unknown"));
        assertThat(errorCode(request("GET", "v2/app/manifests/1"))).isEqualTo("MANIFEST_UNKNOWN");
        assertThat(errorCode(request("GET", "v2/app/blobs/" + unknown))).isEqualTo("BLOB_UNKNOWN");
        assertThat(errorCode(request("DELETE", "v2/app/manifests/1"))).isEqualTo("MANIFEST_UNKNOWN");
        assertThat(errorCode(request("DELETE", "v2/app/blobs/" + unknown))).isEqualTo("BLOB_UNKNOWN");
        // No NAME_UNKNOWN here: that would keep clients from falling back to the referrers tag.
        assertThat(request("GET", "v2/app/referrers/" + unknown)).isInstanceOf(FormatResponse.NotFoundResponse.class);
    }

    @Test
    @DisplayName("HEAD names size and digest, and layers offer ranges")
    void headers() {
        pushImage("app", "1", "config", "layer");
        ContentResponse layer = (ContentResponse) request("HEAD", "v2/app/blobs/" + digest(bytes("layer")));

        assertThat(layer.contentLength()).isEqualTo(5);
        assertThat(layer.headers())
                .containsEntry("Accept-Ranges", "bytes")
                .containsEntry("Docker-Content-Digest", digest(bytes("layer")));
    }

    private static String locationOf(FormatResponse response) {
        return ((EmptyResponse) response).headers().get("Location").replace("/repository/docker-hosted/", "");
    }

    private String list(String path) {
        return body(request("GET", path));
    }

    private static String body(FormatResponse response) {
        return new String(content(response), StandardCharsets.UTF_8);
    }

    private static InputStream breaksOffAfter(String content) {
        var start = new ByteArrayInputStream(bytes(content));
        return new InputStream() {
            @Override
            public int read() throws IOException {
                int next = start.read();
                if (next < 0) {
                    throw new IOException("connection reset");
                }
                return next;
            }
        };
    }
}
