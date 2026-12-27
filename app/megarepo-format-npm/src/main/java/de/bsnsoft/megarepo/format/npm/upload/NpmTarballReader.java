package de.bsnsoft.megarepo.format.npm.upload;

import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

/**
 * Minimal tar.gz reader that extracts {@code package/package.json} from an
 * npm package tarball, together with the two facts a registry derives from
 * the other files: whether the package ships an {@code npm-shrinkwrap.json}
 * and whether it has a {@code binding.gyp}. npm tarballs (created by {@code npm pack}) always
 * place the package contents under a single {@code package/} root directory;
 * we accept any single top-level directory for robustness.
 *
 * <p>Implements just enough of the POSIX ustar format (512-byte header
 * blocks, name at offset 0, octal size at offset 124, name prefix at
 * offset 345) — no external dependency needed.
 */
@Component
public class NpmTarballReader {

    private static final int BLOCK_SIZE = 512;
    private static final int NAME_OFFSET = 0;
    private static final int NAME_LENGTH = 100;
    private static final int SIZE_OFFSET = 124;
    private static final int SIZE_LENGTH = 12;
    private static final int TYPE_OFFSET = 156;
    private static final int MAGIC_OFFSET = 257;
    private static final int PREFIX_OFFSET = 345;
    private static final int PREFIX_LENGTH = 155;
    private static final long MAX_PACKAGE_JSON_SIZE = 5L * 1024 * 1024;

    /** Unpacked bytes to look through; enough for any real package, and a limit for a crafted one. */
    private static final long MAX_UNPACKED_SIZE = 2L * 1024 * 1024 * 1024;

    /** The bytes are not a readable package tarball, and reading them again will not change that. */
    public static class InvalidTarballException extends IOException {
        public InvalidTarballException(String message) {
            super(message);
        }
    }

    public Optional<byte[]> extractPackageJson(byte[] tarballGzBytes) throws IOException {
        return read(new ByteArrayInputStream(tarballGzBytes)).map(NpmTarball::packageJson);
    }

    /**
     * Reads what a registry needs to know about a package from its tarball.
     *
     * <p>Damage behind {@code package.json} does not make the manifest wrong, so it is not an
     * error here; the archive just counts as ending there.
     *
     * @return empty if the archive has no {@code package.json}
     * @throws InvalidTarballException if the bytes are not a gzip-compressed tar archive
     * @throws IOException if the stream itself could not be read
     */
    public Optional<NpmTarball> read(InputStream tarball) throws IOException {
        byte[] packageJson = null;
        boolean shrinkwrap = false;
        boolean bindingGyp = false;
        try (var gzip = new GZIPInputStream(tarball);
                var in = new DataInputStream(gzip)) {
            byte[] header = new byte[BLOCK_SIZE];
            long unpacked = 0;
            while (unpacked < MAX_UNPACKED_SIZE && in.readNBytes(header, 0, BLOCK_SIZE) == BLOCK_SIZE
                    && !isZeroBlock(header)) {
                long size = readOctal(header, SIZE_OFFSET, SIZE_LENGTH);
                byte typeFlag = header[TYPE_OFFSET];
                boolean isRegularFile = typeFlag == 0 || typeFlag == '0';
                String file = isRegularFile ? rootFile(entryName(header)) : null;
                long toSkip = paddedSize(size);

                if ("package.json".equals(file) && packageJson == null) {
                    if (size > MAX_PACKAGE_JSON_SIZE) {
                        throw new InvalidTarballException("package.json too large: " + size + " bytes");
                    }
                    byte[] content = new byte[(int) size];
                    in.readFully(content);
                    packageJson = content;
                    toSkip -= size;
                } else if ("npm-shrinkwrap.json".equals(file)) {
                    shrinkwrap = true;
                } else if ("binding.gyp".equals(file)) {
                    bindingGyp = true;
                }

                skipFully(in, toSkip);
                unpacked += BLOCK_SIZE + paddedSize(size);
            }
        } catch (ZipException | EOFException | InvalidTarballException e) {
            if (packageJson == null) {
                throw e instanceof InvalidTarballException invalid
                        ? invalid
                        : new InvalidTarballException(
                                e.getMessage() != null ? e.getMessage() : "Unexpected end of archive");
            }
        }
        return packageJson == null
                ? Optional.empty()
                : Optional.of(new NpmTarball(packageJson, shrinkwrap, bindingGyp));
    }

    /**
     * The file name of an entry directly below the single top-level directory of the archive
     * (npm calls it {@code package/}, but any name is accepted), otherwise {@code null}.
     */
    private static String rootFile(String name) {
        String normalized = name.startsWith("./") ? name.substring(2) : name;
        int slash = normalized.indexOf('/');
        return slash > 0 && normalized.indexOf('/', slash + 1) < 0 ? normalized.substring(slash + 1) : null;
    }

    /**
     * The path of an entry. A path over 100 bytes is split into prefix and name; ignoring the
     * prefix would make the package.json of a bundled dependency look like the package's own.
     */
    private static String entryName(byte[] header) {
        String name = readString(header, NAME_OFFSET, NAME_LENGTH);
        // GNU tar ("ustar  ") uses the prefix field for something else.
        boolean posix = "ustar".equals(readString(header, MAGIC_OFFSET, 6));
        String prefix = posix ? readString(header, PREFIX_OFFSET, PREFIX_LENGTH) : "";
        return prefix.isEmpty() ? name : prefix + "/" + name;
    }

    private static long paddedSize(long size) {
        long remainder = size % BLOCK_SIZE;
        return remainder == 0 ? size : size + (BLOCK_SIZE - remainder);
    }

    private static void skipFully(InputStream in, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new EOFException("Unexpected end of tar archive");
                }
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    private static boolean isZeroBlock(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static String readString(byte[] header, int offset, int length) {
        int end = offset;
        while (end < offset + length && header[end] != 0) {
            end++;
        }
        return new String(header, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static long readOctal(byte[] header, int offset, int length) throws IOException {
        String raw = readString(header, offset, length).trim();
        if (raw.isEmpty()) {
            return 0;
        }
        try {
            return Long.parseUnsignedLong(raw, 8);
        } catch (NumberFormatException e) {
            throw new InvalidTarballException("Invalid octal field in tar header: '" + raw + "'");
        }
    }
}
