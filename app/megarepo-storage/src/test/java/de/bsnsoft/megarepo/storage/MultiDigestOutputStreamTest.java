package de.bsnsoft.megarepo.storage;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MultiDigestOutputStreamTest {

    private static final byte[] DATA = "Hello, World!".getBytes(StandardCharsets.UTF_8);

    private final ByteArrayOutputStream target = new ByteArrayOutputStream();
    private final MultiDigestOutputStream stream = new MultiDigestOutputStream(target);

    @Test
    void knownData() throws Exception {
        stream.write(DATA);

        assertArrayEquals(DATA, target.toByteArray());
        assertEquals(DATA.length, stream.size());
        assertEquals(checksumsOf(DATA), stream.checksums());
    }

    @Test
    void nothingWritten() throws Exception {
        assertEquals(0, stream.size());
        assertEquals(checksumsOf(new byte[0]), stream.checksums());
    }

    @Test
    void singleBytesAndPartsOfABuffer() throws Exception {
        stream.write(DATA[0]);
        stream.write(DATA, 1, 5);
        stream.write(DATA, 6, DATA.length - 6);

        assertArrayEquals(DATA, target.toByteArray());
        assertEquals(DATA.length, stream.size());
        assertEquals(checksumsOf(DATA), stream.checksums());
    }

    private static Map<String, String> checksumsOf(byte[] data) throws NoSuchAlgorithmException, IOException {
        return Map.of(
                "md5", checksum("MD5", data),
                "sha1", checksum("SHA-1", data),
                "sha256", checksum("SHA-256", data),
                "sha512", checksum("SHA-512", data));
    }

    private static String checksum(String algorithm, byte[] data) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(data));
    }
}
