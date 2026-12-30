package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.EmptyResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.core.storage.TemporaryFiles;
import jakarta.servlet.ServletInputStream;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * {@code POST …/blobs/uploads/?digest=…} carries the blob in the body and its
 * digest in the query string. Asking the container for the digest as a
 * <em>parameter</em> makes it parse a form-labelled body first, and the blob is
 * gone before the handler reads it.
 */
class DockerMonolithicUploadTest {

    private static final RepositoryConfig REPO = new RepositoryConfig(
            UUID.randomUUID(), "docker-hosted", "docker", RepositoryType.HOSTED, true, "default", Map.of());

    private static final byte[] BLOB = "layer=1&more".getBytes(StandardCharsets.UTF_8);

    private final AtomicReference<byte[]> stored = new AtomicReference<>();
    private DockerRequestHandler handler;

    @BeforeEach
    void setUp(@TempDir Path temporaryDirectory) throws IOException {
        DockerAssets assets = mock(DockerAssets.class);
        doAnswer(call -> {
            var content = new ByteArrayOutputStream();
            call.getArgument(3, BlobContent.class).writeTo(content);
            stored.set(content.toByteArray());
            return (long) content.size();
        }).when(assets).storeBlob(any(), anyString(), anyString(), any(), any());
        var properties = new DockerProperties(
                new DockerProperties.Gc(Duration.ofHours(24)), new DockerProperties.Proxy(List.of()));
        handler = new DockerRequestHandler(
                null, assets, new DockerUploads(properties, new TemporaryFiles(temporaryDirectory)),
                null, null, null, null, null, null, null);
    }

    @Test
    void formLabelledBlobIsStoredIntact() throws Exception {
        String digest = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(BLOB));

        assertThat(post("digest=" + digest)).isInstanceOf(CreatedResponse.class);
        assertThat(stored.get()).isEqualTo(BLOB);

        // Clients that percent-encode the colon mean the same digest.
        stored.set(null);
        assertThat(post("digest=" + digest.replace(":", "%3A"))).isInstanceOf(CreatedResponse.class);
        assertThat(stored.get()).isEqualTo(BLOB);
    }

    @Test
    void withoutDigestAnUploadSessionIsOpened() {
        FormatResponse response = post(null);

        assertThat(response).isInstanceOf(EmptyResponse.class);
        assertThat(((EmptyResponse) response).headers()).containsKey("Docker-Upload-UUID");
        assertThat(stored.get()).isNull();
    }

    private FormatResponse post(String query) {
        var request = new FormParsingRequest("/repository/docker-hosted/v2/app/blobs/uploads/");
        request.setQueryString(query);
        request.setContentType("application/x-www-form-urlencoded");
        request.setContent(BLOB);
        return handler.handleHostedPut(REPO, "v2/app/blobs/uploads", request);
    }

    /** Behaves like Tomcat: the first parameter access of a form POST reads the whole body. */
    private static final class FormParsingRequest extends MockHttpServletRequest {

        FormParsingRequest(String uri) {
            super("POST", uri);
        }

        @Override
        public String getParameter(String name) {
            try {
                ServletInputStream body = getInputStream();
                body.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (getQueryString() == null) {
                return null;
            }
            for (String pair : getQueryString().split("&")) {
                if (pair.startsWith(name + "=")) {
                    return java.net.URLDecoder.decode(pair.substring(name.length() + 1), StandardCharsets.UTF_8);
                }
            }
            return null;
        }
    }
}
