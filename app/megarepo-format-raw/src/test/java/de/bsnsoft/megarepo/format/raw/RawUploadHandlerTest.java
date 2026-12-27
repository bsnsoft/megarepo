package de.bsnsoft.megarepo.format.raw;

import de.bsnsoft.megarepo.core.format.ComponentUpload;
import de.bsnsoft.megarepo.core.format.ComponentUpload.UploadFile;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RawUploadHandlerTest {

    private static final RepositoryConfig REPO = new RepositoryConfig(
            UUID.randomUUID(), "raw-hosted", "raw", RepositoryType.HOSTED, true, "default", Map.of());

    @Mock
    private AssetStore assetStore;

    @Captor
    private ArgumentCaptor<List<AssetUpload>> uploads;

    private RawUploadHandler handler;

    @BeforeEach
    void setUp() {
        handler = new RawUploadHandler(assetStore, new RawCoordinateExtractor());
        lenient().when(assetStore.store(uploads.capture(), any())).thenReturn(new CreatedResponse("first", Map.of()));
    }

    private List<String> storedPaths() {
        return uploads.getValue().stream().map(AssetUpload::path).toList();
    }

    private static UploadFile file(String filename) {
        return new UploadFile(
                "file", filename, "application/zip", () -> new ByteArrayInputStream(new byte[] {1}), 1);
    }

    @Test
    void upload_withDirectory_targetsDirectoryPlusFilename() {
        var result = handler.handleUpload(
                REPO, new ComponentUpload(Map.of("directory", "releases/v1"), List.of(file("app.zip")), "admin", "ip"));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals(List.of("releases/v1/app.zip"), storedPaths());
        assertEquals("releases/v1/app.zip", ((CreatedResponse) result).path());
    }

    @Test
    void upload_withExplicitPath_usesPathDirectly() {
        var result = handler.handleUpload(
                REPO, new ComponentUpload(Map.of("path", "/some/dir/renamed.zip"), List.of(file("app.zip")), "admin", "ip"));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals(List.of("some/dir/renamed.zip"), storedPaths());
        assertEquals("some/dir/renamed.zip", ((CreatedResponse) result).path());
    }

    @Test
    void upload_multipleFilesWithExplicitPath_returnsError() {
        var result = handler.handleUpload(
                REPO,
                new ComponentUpload(Map.of("path", "x.zip"), List.of(file("a.zip"), file("b.zip")), "admin", "ip"));

        assertInstanceOf(ErrorResponse.class, result);
        verifyNoInteractions(assetStore);
    }

    @Test
    void upload_withoutDirectory_usesFilenameAsPath() {
        var result = handler.handleUpload(
                REPO, new ComponentUpload(Map.of(), List.of(file("standalone.bin")), "admin", "ip"));

        assertInstanceOf(CreatedResponse.class, result);
        assertEquals(List.of("standalone.bin"), storedPaths());
        assertEquals("standalone.bin", ((CreatedResponse) result).path());
    }

    @Test
    void upload_severalFiles_areStoredTogether() {
        var result = handler.handleUpload(
                REPO, new ComponentUpload(Map.of(), List.of(file("a.zip"), file("b.zip")), "admin", "ip"));

        assertEquals(List.of("a.zip", "b.zip"), storedPaths());
        assertEquals("b.zip", ((CreatedResponse) result).path());
    }

    @Test
    void upload_refused_returnsTheRefusal() {
        var refusal = new ErrorResponse(400, "read only");
        when(assetStore.store(any(), any())).thenReturn(refusal);

        assertSame(refusal, handler.handleUpload(
                REPO, new ComponentUpload(Map.of(), List.of(file("a.zip")), "admin", "ip")));
    }
}
