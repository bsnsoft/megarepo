package de.bsnsoft.megarepo.format.docker;

import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobRef;
import de.bsnsoft.megarepo.core.storage.BlobStore;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.storage.BlobStoreManager;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
    void setUp() {
        BlobStore blobStore = mock(BlobStore.class);
        when(blobStore.store(any(InputStream.class), anyLong(), any())).thenAnswer(call -> {
            stored.set(call.getArgument(0, InputStream.class).readAllBytes());
            return new BlobRef("default", "blob-1");
        });
        BlobStoreManager blobStoreManager = mock(BlobStoreManager.class);
        when(blobStoreManager.get(anyString())).thenReturn(blobStore);
        handler = new DockerRequestHandler(
                mock(AssetJpaRepository.class), null, blobStoreManager, new DockerCoordinateExtractor(), null, null);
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

        assertThat(response).isInstanceOf(CreatedResponse.class);
        assertThat(((CreatedResponse) response).headers()).containsKey("Docker-Upload-UUID");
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
