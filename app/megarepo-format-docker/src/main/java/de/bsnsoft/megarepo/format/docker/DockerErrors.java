package de.bsnsoft.megarepo.format.docker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.bsnsoft.megarepo.core.format.FormatResponse;
import de.bsnsoft.megarepo.core.format.FormatResponse.ErrorResponseWithHeaders;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Error responses in the format of the registry protocol. Clients show the message of the
 * first error and decide by its code what to do next.
 */
final class DockerErrors {

    static final Map<String, String> VERSION_HEADER = Map.of("Docker-Distribution-API-Version", "registry/2.0");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DockerErrors() {}

    static FormatResponse error(int status, String code, String message) {
        return error(status, code, message, Map.of());
    }

    static FormatResponse error(int status, String code, String message, Map<String, String> headers) {
        Map<String, String> all = new HashMap<>(VERSION_HEADER);
        all.putAll(headers);
        try {
            String body = MAPPER.writeValueAsString(
                    Map.of("errors", List.of(Map.of("code", code, "message", message, "detail", Map.of()))));
            return new ErrorResponseWithHeaders(status, message, all, body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
