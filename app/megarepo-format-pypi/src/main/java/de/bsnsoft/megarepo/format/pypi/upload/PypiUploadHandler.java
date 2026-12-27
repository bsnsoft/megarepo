package de.bsnsoft.megarepo.format.pypi.upload;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.format.pypi.naming.PythonNameNormalizer;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

/**
 * Handles PyPI upload requests (twine/pip upload).
 * Parses multipart form data with fields: :action, name, version, content (file).
 */
@Component
public class PypiUploadHandler {

    private static final Logger log = LoggerFactory.getLogger(PypiUploadHandler.class);

    private final AssetStore assetStore;
    private final PythonNameNormalizer nameNormalizer;

    public PypiUploadHandler(AssetStore assetStore, PythonNameNormalizer nameNormalizer) {
        this.assetStore = assetStore;
        this.nameNormalizer = nameNormalizer;
    }

    public FormatResponse handleUpload(RepositoryConfig repo, HttpServletRequest request) {
        try {
            if (exceedsSizeLimit(request)) {
                return new ErrorResponse(413, "Upload exceeds the configured multipart size limit");
            }

            // Parse multipart fields
            String name = getPartValue(request, "name");
            String version = getPartValue(request, "version");
            Part filePart = request.getPart("content");

            if (name == null || name.isBlank()) {
                return new ErrorResponse(400, "Missing required field: name");
            }
            if (version == null || version.isBlank()) {
                return new ErrorResponse(400, "Missing required field: version");
            }
            if (filePart == null) {
                return new ErrorResponse(400, "Missing required field: content");
            }

            String contentType = filePart.getContentType() != null
                    ? filePart.getContentType()
                    : "application/octet-stream";

            return storeDistribution(
                    repo,
                    name,
                    version,
                    filePart.getSubmittedFileName(),
                    BlobContent.of(filePart.getInputStream()),
                    contentType,
                    request.getRemoteUser(),
                    request.getRemoteAddr());

        } catch (IOException | ServletException e) {
            log.error("Failed to handle PyPI upload: {}", e.getMessage(), e);
            return new ErrorResponse(500, "Failed to process upload: " + e.getMessage());
        }
    }

    /**
     * Parses the multipart body, which happens on first access, and reports whether
     * the container refused it for its size. It signals that with an
     * {@code IllegalStateException}, which would otherwise surface as a 409 — and
     * {@code twine upload --skip-existing} takes a 409 for "already published".
     */
    private static boolean exceedsSizeLimit(HttpServletRequest request) throws IOException, ServletException {
        try {
            request.getParts();
            return false;
        } catch (IllegalStateException e) {
            log.warn("Rejected PyPI upload: {}", e.getMessage());
            return true;
        }
    }

    /**
     * Stores a PyPI distribution file — the shared core of both twine uploads
     * (multipart POST) and manual uploads (Web-UI / REST). The simple index is
     * generated dynamically from components/assets, so no metadata
     * regeneration is needed.
     */
    public FormatResponse storeDistribution(
            RepositoryConfig repo,
            String name,
            String version,
            String filename,
            BlobContent content,
            String contentType,
            String username,
            String clientIp) {
        String normalizedName = nameNormalizer.normalize(name);
        if (filename == null || filename.isBlank()) {
            filename = normalizedName + "-" + version + ".tar.gz";
        }
        return assetStore.store(new AssetUpload(repo, username, clientIp)
                .component(new ComponentCoordinates(null, normalizedName, version, Map.of()))
                .file("packages/" + filename, contentType, content));
    }

    private String getPartValue(HttpServletRequest request, String name)
            throws IOException, ServletException {
        Part part = request.getPart(name);
        if (part == null) {
            return null;
        }
        return new String(part.getInputStream().readAllBytes()).trim();
    }
}
