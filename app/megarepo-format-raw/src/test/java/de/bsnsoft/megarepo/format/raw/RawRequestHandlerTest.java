package de.bsnsoft.megarepo.format.raw;

import de.bsnsoft.megarepo.core.format.FormatResponse.ContentResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.NotFoundResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.AssetEntity;
import de.bsnsoft.megarepo.database.repository.AssetJpaRepository;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RawRequestHandlerTest {

    @Mock
    private AssetJpaRepository assetRepository;

    @Mock
    private AssetStore assetStore;

    @Mock
    private HttpServletRequest request;

    private RawRequestHandler handler;

    private static final UUID REPO_ID = UUID.randomUUID();
    private static final String BLOB_STORE_NAME = "default";
    private static final RepositoryConfig REPO_CONFIG = new RepositoryConfig(
            REPO_ID, "raw-hosted", "raw", RepositoryType.HOSTED, true, BLOB_STORE_NAME, Map.of());

    @BeforeEach
    void setUp() {
        RawCoordinateExtractor extractor = new RawCoordinateExtractor();
        handler = new RawRequestHandler(assetRepository, assetStore, extractor);
    }

    @Test
    void handleHostedGet_assetNotFound_returnsNotFound() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "test.txt")).thenReturn(Optional.empty());

        var response = handler.handleHostedGet(REPO_CONFIG, "test.txt", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleHostedGet_assetFound_returnsContent() {
        AssetEntity asset = new AssetEntity();
        var content = new ContentResponse(InputStream.nullInputStream(), "text/plain", 42, Map.of(), Map.of());
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "test.txt")).thenReturn(Optional.of(asset));
        when(assetStore.serve(asset)).thenReturn(content);

        assertSame(content, handler.handleHostedGet(REPO_CONFIG, "test.txt", request));
    }

    @Test
    void handleHostedPut_storesTheFileWithItsCoordinates() throws IOException {
        when(request.getInputStream()).thenReturn(createServletInputStream("hello world".getBytes()));
        when(request.getContentType()).thenReturn("text/plain");
        var created = new CreatedResponse("docs/readme.txt", Map.of());
        ArgumentCaptor<AssetUpload> upload = ArgumentCaptor.forClass(AssetUpload.class);
        when(assetStore.store(upload.capture())).thenReturn(created);

        assertSame(created, handler.handleHostedPut(REPO_CONFIG, "docs/readme.txt", request));

        assertEquals("docs/readme.txt", upload.getValue().path());
        assertEquals("docs", upload.getValue().component().namespace());
        assertEquals("readme.txt", upload.getValue().component().name());
        assertEquals("1", upload.getValue().component().version());
    }

    @Test
    void handleHostedDelete_assetNotFound_returnsNotFound() {
        var response = handler.handleHostedDelete(REPO_CONFIG, "missing.txt", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleHostedDelete_assetFound_returnsContent() {
        when(assetStore.delete(REPO_ID, "delete-me.txt")).thenReturn(true);

        var response = handler.handleHostedDelete(REPO_CONFIG, "delete-me.txt", request);

        assertInstanceOf(ContentResponse.class, response);
    }

    @Test
    void handleProxyGet_delegatesToLookup() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "proxy-file.txt"))
                .thenReturn(Optional.empty());

        var response = handler.handleProxyGet(REPO_CONFIG, "proxy-file.txt", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void handleGroupGet_delegatesToLookup() {
        when(assetRepository.findByRepositoryIdAndPath(REPO_ID, "group-file.txt"))
                .thenReturn(Optional.empty());

        var response = handler.handleGroupGet(REPO_CONFIG, "group-file.txt", request);

        assertInstanceOf(NotFoundResponse.class, response);
    }

    @Test
    void isMetadataPath_alwaysFalse() {
        assertFalse(handler.isMetadataPath("anything"));
        assertFalse(handler.isMetadataPath("maven-metadata.xml"));
    }

    @Test
    void mergeMetadata_alwaysEmpty() {
        assertTrue(handler.mergeMetadata(REPO_CONFIG, "path", java.util.List.of()).isEmpty());
    }

    @Test
    void handleHostedPut_invalidPath_returnsError() {
        var response = handler.handleHostedPut(REPO_CONFIG, "/", request);

        assertInstanceOf(ErrorResponse.class, response);
        assertEquals(400, ((ErrorResponse) response).statusCode());
        verifyNoInteractions(assetStore);
    }

    private ServletInputStream createServletInputStream(byte[] data) {
        ByteArrayInputStream byteStream = new ByteArrayInputStream(data);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return byteStream.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                // no-op
            }

            @Override
            public int read() {
                return byteStream.read();
            }
        };
    }
}
