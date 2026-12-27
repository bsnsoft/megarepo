package de.bsnsoft.megarepo.format.raw;

import de.bsnsoft.megarepo.core.format.ComponentCoordinates;
import de.bsnsoft.megarepo.core.format.ComponentUpload;
import de.bsnsoft.megarepo.core.format.ComponentUpload.UploadFile;
import de.bsnsoft.megarepo.core.format.ComponentUploadHandler;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.CreatedResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponse;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.repository.assets.AssetStore;
import de.bsnsoft.megarepo.repository.assets.AssetUpload;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Manual upload (Web-UI / REST) for raw hosted repositories — equivalent to a
 * direct {@code PUT /repository/<repo>/<path>}.
 *
 * <p>Fields: optional {@code directory} (prefix for all files), optional
 * {@code path} (full target path, single file only — overrides directory).
 */
@Component
public class RawUploadHandler implements ComponentUploadHandler {

    private final AssetStore assetStore;
    private final RawCoordinateExtractor coordinateExtractor;

    public RawUploadHandler(AssetStore assetStore, RawCoordinateExtractor coordinateExtractor) {
        this.assetStore = assetStore;
        this.coordinateExtractor = coordinateExtractor;
    }

    @Override
    public FormatResponse handleUpload(RepositoryConfig repo, ComponentUpload upload) {
        if (upload.files().isEmpty()) {
            return new ErrorResponse(400, "No file uploaded");
        }

        String explicitPath = upload.field("path");
        if (explicitPath != null && upload.files().size() > 1) {
            return new ErrorResponse(400, "'path' can only be used with a single file — use 'directory' instead");
        }

        String directory = normalizeDirectory(upload.field("directory"));

        // Stored together: either all of them or none
        Map<String, AssetUpload> uploads = new LinkedHashMap<>();
        for (UploadFile file : upload.files()) {
            String target = explicitPath != null ? stripLeadingSlashes(explicitPath) : directory + file.filename();
            if (target.isBlank()) {
                return new ErrorResponse(400, "Cannot determine target path for upload");
            }
            Optional<ComponentCoordinates> coordinates = coordinateExtractor.extractFromPath(target);
            if (coordinates.isEmpty()) {
                return new ErrorResponse(400, "Invalid path: " + target);
            }
            uploads.put(target, new AssetUpload(repo, upload.username(), upload.clientIp())
                    .component(coordinates.get())
                    .identifiedByDigest()
                    .file(target, file.contentType() != null ? file.contentType() : "application/octet-stream",
                            file.content()));
        }

        FormatResponse result = assetStore.store(List.copyOf(uploads.values()), components -> {});
        return result instanceof CreatedResponse
                ? new CreatedResponse(List.copyOf(uploads.keySet()).getLast(), Map.of())
                : result;
    }

    private static String normalizeDirectory(String directory) {
        if (directory == null) {
            return "";
        }
        String normalized = stripLeadingSlashes(directory.trim());
        if (!normalized.isEmpty() && !normalized.endsWith("/")) {
            normalized += "/";
        }
        return normalized;
    }

    private static String stripLeadingSlashes(String value) {
        int i = 0;
        while (i < value.length() && value.charAt(i) == '/') {
            i++;
        }
        return value.substring(i);
    }
}
