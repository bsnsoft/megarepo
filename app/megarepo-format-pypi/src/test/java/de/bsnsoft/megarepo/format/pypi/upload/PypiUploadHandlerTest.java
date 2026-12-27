package de.bsnsoft.megarepo.format.pypi.upload;

import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.format.pypi.naming.PythonNameNormalizer;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PypiUploadHandlerTest {

    @Test
    void uploadBeyondTheSizeLimitIsAnsweredWith413() throws Exception {
        // How Tomcat reports a body beyond spring.servlet.multipart.max-file-size.
        var tooLarge = new IllegalStateException("the request was rejected because its size exceeds the maximum");
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParts()).thenThrow(tooLarge);
        when(request.getPart(anyString())).thenThrow(tooLarge);
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "pypi-hosted", "pypi", RepositoryType.HOSTED, true, "default", Map.of());

        var response = new PypiUploadHandler(null, null).handleUpload(repo, request);

        assertThat(response).isInstanceOfSatisfying(
                ErrorResponse.class, error -> assertThat(error.statusCode()).isEqualTo(413));
    }

    @Test
    void distributionIsStoredUnderItsFilename_andItsNormalizedName() {
        var repo = new RepositoryConfig(
                UUID.randomUUID(), "pypi-hosted", "pypi", RepositoryType.HOSTED, true, "default", Map.of());
        AssetStore assetStore = mock(AssetStore.class);
        var handler = new PypiUploadHandler(assetStore, new PythonNameNormalizer());
        ArgumentCaptor<AssetUpload> upload = ArgumentCaptor.forClass(AssetUpload.class);

        handler.storeDistribution(repo, "My.Package", "1.0", "My.Package-1.0-py3-none-any.whl",
                BlobContent.of(new byte[1]), "application/zip", "alice", "ip");
        handler.storeDistribution(repo, "My.Package", "1.0", null,
                BlobContent.of(new byte[1]), "application/zip", "alice", "ip");

        verify(assetStore, times(2)).store(upload.capture());
        assertThat(upload.getAllValues()).extracting(AssetUpload::path)
                .containsExactly("packages/My.Package-1.0-py3-none-any.whl", "packages/my-package-1.0.tar.gz");
        assertThat(upload.getValue().component().name()).isEqualTo("my-package");
        assertThat(upload.getValue().component().version()).isEqualTo("1.0");
    }
}
