package de.bsnsoft.megarepo.repository.hosted;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.WritePolicy;
import de.bsnsoft.megarepo.database.entity.AssetEntity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Applies the {@link WritePolicy} of a hosted repository to an upload.
 *
 * <p>Every format asks here before it stores a file, in the code its native upload and the REST
 * upload share. What may be written again under {@link WritePolicy#ALLOW_ONCE} — Maven metadata
 * and snapshots, npm dist-tags — is the format's knowledge, so the format decides not to ask.
 *
 * <p>Status and wording are those of Nexus, because clients recognize them: {@code twine upload
 * --skip-existing} looks for "updating asset" in a 400.
 */
public final class WritePolicyGuard {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private WritePolicyGuard() {}

    /** The refusal if the repository takes no uploads at all. */
    public static Optional<FormatResponse> refuseWrite(RepositoryConfig repo) {
        return repo.writePolicy() == WritePolicy.DENY
                ? Optional.of(refusal("Repository is read only: " + repo.name()))
                : Optional.empty();
    }

    /**
     * The refusal if this file may not be stored: because the repository takes no uploads, or
     * because the file is there already and must not be replaced.
     *
     * @param stored what the repository holds under the path
     */
    public static Optional<FormatResponse> refuseStore(RepositoryConfig repo, Optional<AssetEntity> stored) {
        if (repo.writePolicy() == WritePolicy.ALLOW_ONCE
                && stored.isPresent()
                && stored.get().getBlobRef() != null) {
            return Optional.of(refusal("Repository does not allow updating assets: " + repo.name()
                    + " (" + stored.get().getPath() + " already exists)"));
        }
        return refuseWrite(repo);
    }

    /**
     * Reads the rest of a refused upload. A client that is still sending when the connection
     * closes reports a broken pipe instead of the reason.
     */
    public static void drain(InputStream body) {
        try {
            body.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            // The client is gone, so there is nobody left to answer.
        }
    }

    /**
     * One body for all clients: Maven prints an RFC 9457 problem ({@code detail}), npm prints
     * {@code error}, twine and curl show the text as it is.
     */
    private static FormatResponse refusal(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", "Bad Request");
        body.put("status", 400);
        body.put("detail", message);
        body.put("error", message);
        try {
            return new ErrorResponseWithHeaders(
                    400,
                    message,
                    Map.of("Content-Type", "application/problem+json"),
                    MAPPER.writeValueAsString(body));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
