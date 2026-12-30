package de.bsnsoft.megarepo.rest.dto.component;

import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

public record AssetXO(
        UUID id,
        String downloadUrl,
        String path,
        String repository,
        String format,
        String checksumMd5,
        String checksumSha1,
        String checksumSha256,
        String checksumSha512,
        String contentType,
        Instant lastModified,
        Instant lastDownloaded,
        long fileSize) {

    /**
     * The address of a file. Its name can contain anything, a space for instance. Up to 0.12.0
     * a file was stored as the client had written it ({@code a%20b.txt}), and that stays as it is.
     */
    public static String downloadUrl(String repository, String path) {
        return "/repository/" + UriUtils.encodePath(repository + "/" + path, StandardCharsets.UTF_8)
                .replaceAll("%25([0-9A-Fa-f]{2})", "%$1");
    }
}
