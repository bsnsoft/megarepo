package de.bsnsoft.megarepo.rest.controller;

import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;

/** The address of something that has been created, for the header {@code Location}. */
final class CreatedAt {

    private CreatedAt() {}

    /** @param name as somebody has chosen it, so it can contain spaces and the like */
    static URI of(String collection, String name) {
        return URI.create(collection + "/" + UriUtils.encodePathSegment(name, StandardCharsets.UTF_8));
    }
}
