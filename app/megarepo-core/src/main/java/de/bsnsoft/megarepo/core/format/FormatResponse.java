package de.bsnsoft.megarepo.core.format;

import java.io.InputStream;
import java.util.Map;

public sealed interface FormatResponse {

    /**
     * The repository looked and has nothing at this path.
     *
     * <p>A 404 has two spellings in this hierarchy, {@link NotFoundResponse} and
     * an {@link ErrorResponse} with status 404. Callers that search on after a
     * miss must treat them alike, so they ask this instead of testing a type.
     */
    default boolean isNotFound() {
        return this instanceof NotFoundResponse || statusOf(this) == 404;
    }

    /**
     * The repository could not answer: a failing upstream, a timeout, an internal
     * error. This says nothing about whether the artifact exists, which is what
     * separates it from {@link #isNotFound()}.
     */
    default boolean isServerError() {
        return statusOf(this) >= 500;
    }

    private static int statusOf(FormatResponse response) {
        return switch (response) {
            case ErrorResponse error -> error.statusCode();
            case ErrorResponseWithHeaders error -> error.statusCode();
            default -> 0;
        };
    }

    record ContentResponse(
            InputStream content,
            String contentType,
            long contentLength,
            Map<String, String> headers,
            Map<String, String> checksums
    ) implements FormatResponse {
    }

    record NotFoundResponse(String message) implements FormatResponse {
    }

    record RedirectResponse(String location) implements FormatResponse {
    }

    record ErrorResponse(int statusCode, String message) implements FormatResponse {
    }

    /**
     * Error response with custom headers and optional JSON body.
     * Used by Docker token auth to return {@code Www-Authenticate} headers on 401.
     */
    record ErrorResponseWithHeaders(int statusCode, String message, Map<String, String> headers, String body)
            implements FormatResponse {
    }

    record CreatedResponse(String path, Map<String, String> headers) implements FormatResponse {
    }
}
