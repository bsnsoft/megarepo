package de.bsnsoft.megarepo.format.docker;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/** Digests as the registry protocol writes them: {@code sha256:} and 64 hexadecimal digits. */
final class DockerDigest {

    static final String PREFIX = "sha256:";

    private static final Pattern VALID = Pattern.compile("sha256:[a-f0-9]{64}");

    private DockerDigest() {}

    static boolean isValid(String digest) {
        return digest != null && VALID.matcher(digest).matches();
    }

    /** The hexadecimal part, which is what {@code assets.checksum_sha256} holds. */
    static Optional<String> hex(String digest) {
        return isValid(digest) ? Optional.of(digest.substring(PREFIX.length())) : Optional.empty();
    }

    static String of(byte[] content) {
        return format(newMessageDigest().digest(content));
    }

    /** The digest of everything the given one has been fed with. */
    static String of(MessageDigest finished) {
        return format(finished.digest());
    }

    static MessageDigest newMessageDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String format(byte[] hash) {
        return PREFIX + HexFormat.of().formatHex(hash);
    }
}
