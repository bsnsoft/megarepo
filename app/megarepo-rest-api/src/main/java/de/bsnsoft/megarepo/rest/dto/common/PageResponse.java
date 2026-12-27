package de.bsnsoft.megarepo.rest.dto.common;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * @param continuationToken pass it to the next request; {@code null} on the last page
 * @param total             how many items there are on all pages, left out by endpoints that do not count
 */
public record PageResponse<T>(
        List<T> items, String continuationToken, @JsonInclude(JsonInclude.Include.NON_NULL) Long total) {

    public PageResponse(List<T> items, String continuationToken) {
        this(items, continuationToken, null);
    }
}
