package de.bsnsoft.megarepo.storage;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** Computes size and checksums of everything that is written through it. */
public class MultiDigestOutputStream extends FilterOutputStream {

    private final Map<String, MessageDigest> digests = new LinkedHashMap<>();
    private long size;

    public MultiDigestOutputStream(OutputStream out) {
        super(out);
        digests.put("md5", digest("MD5"));
        digests.put("sha1", digest("SHA-1"));
        digests.put("sha256", digest("SHA-256"));
        digests.put("sha512", digest("SHA-512"));
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Missing digest algorithm", e);
        }
    }

    @Override
    public void write(int value) throws IOException {
        out.write(value);
        digests.values().forEach(digest -> digest.update((byte) value));
        size++;
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws IOException {
        out.write(buffer, offset, length);
        digests.values().forEach(digest -> digest.update(buffer, offset, length));
        size += length;
    }

    /** The checksums of what has been written, in hexadecimal. To be called once, at the end. */
    public Map<String, String> checksums() {
        Map<String, String> checksums = new LinkedHashMap<>();
        digests.forEach((name, digest) -> checksums.put(name, HexFormat.of().formatHex(digest.digest())));
        return checksums;
    }

    public long size() {
        return size;
    }
}
