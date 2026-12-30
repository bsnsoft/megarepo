package de.bsnsoft.megarepo.core.format;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;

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
     * error, or an upstream that has had too many requests (429). This says nothing
     * about whether the artifact exists, which is what separates it from
     * {@link #isNotFound()}.
     */
    default boolean isServerError() {
        return statusOf(this) >= 500 || statusOf(this) == 429;
    }

    /** The status of an error, 0 for everything else. */
    default int errorStatus() {
        return this instanceof NotFoundResponse ? 404 : statusOf(this);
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

        /**
         * An error whose message reaches the client. The one of an {@link ErrorResponse}
         * does not: the container's error page leaves it out. The message must therefore
         * be fit for everybody who may read from the repository.
         */
        public static ErrorResponseWithHeaders readable(int statusCode, String message) {
            String body = JsonNodeFactory.instance.objectNode()
                    .put("status", statusCode)
                    .put("error", message) // the field npm prints
                    .toString();
            return new ErrorResponseWithHeaders(statusCode, message, Map.of(), body);
        }

        /**
         * The refusal of an upload, with one body for all clients: Maven prints an RFC 9457 problem
         * ({@code detail}), npm prints {@code error}, twine and curl show the text as it is.
         *
         * @param title the reason phrase of the status
         */
        public static ErrorResponseWithHeaders refusal(int statusCode, String title, String message) {
            String body = JsonNodeFactory.instance.objectNode()
                    .put("type", "about:blank")
                    .put("title", title)
                    .put("status", statusCode)
                    .put("detail", message)
                    .put("error", message)
                    .toString();
            return new ErrorResponseWithHeaders(
                    statusCode, message, Map.of("Content-Type", "application/problem+json"), body);
        }
    }

    record CreatedResponse(String path, Map<String, String> headers) implements FormatResponse {
    }

    /**
     * A success that neither stored nor serves an artifact, and has no body. The Docker
     * protocol answers most steps of an upload and every delete this way (202 or 204).
     */
    record EmptyResponse(int statusCode, Map<String, String> headers) implements FormatResponse {
    }
}
