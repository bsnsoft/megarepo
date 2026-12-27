package de.bsnsoft.megarepo.format.npm.upload;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/** Builds package tarballs (tar.gz, ustar format) for tests. */
public final class TestTarball {

    private TestTarball() {}

    /** A tarball with these entries, in iteration order of the map. */
    public static byte[] of(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            write(tar, "", entry.getKey(), entry.getValue());
        }
        tar.write(new byte[1024]); // two zero blocks = end of archive
        return gzip(tar.toByteArray());
    }

    /** A tarball that holds nothing but this {@code package/package.json}. */
    public static byte[] withPackageJson(String packageJson) throws IOException {
        return of(Map.of("package/package.json", packageJson.getBytes(StandardCharsets.UTF_8)));
    }

    static void write(ByteArrayOutputStream tar, String prefix, String name, byte[] content) throws IOException {
        tar.write(header(prefix, name, content.length));
        tar.write(content);
        tar.write(new byte[(512 - (content.length % 512)) % 512]);
    }

    static byte[] gzip(byte[] tar) throws IOException {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(gz)) {
            gzip.write(tar);
        }
        return gz.toByteArray();
    }

    static byte[] header(String prefix, String name, int size) {
        byte[] header = new byte[512];
        copy(name, header, 0);
        copy(prefix, header, 345);
        writeOctal(header, 100, 8, 0644);       // mode
        writeOctal(header, 108, 8, 0);          // uid
        writeOctal(header, 116, 8, 0);          // gid
        writeOctal(header, 124, 12, size);      // size
        writeOctal(header, 136, 12, 0);         // mtime
        Arrays.fill(header, 148, 156, (byte) ' '); // checksum placeholder
        header[156] = '0';                      // type: regular file
        copy("ustar\0", header, 257);

        int checksum = 0;
        for (byte b : header) {
            checksum += b & 0xFF;
        }
        copy("%06o\0 ".formatted(checksum), header, 148);
        return header;
    }

    private static void writeOctal(byte[] header, int offset, int length, long value) {
        copy(("%0" + (length - 1) + "o\0").formatted(value), header, offset);
    }

    private static void copy(String text, byte[] header, int offset) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, offset, bytes.length);
    }
}
