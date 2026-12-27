package de.bsnsoft.megarepo.format.pypi.upload;

import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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

        var response = new PypiUploadHandler(null, null, null, null, null).handleUpload(repo, request);

        assertThat(response).isInstanceOfSatisfying(
                ErrorResponse.class, error -> assertThat(error.statusCode()).isEqualTo(413));
    }
}
