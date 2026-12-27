package de.bsnsoft.megarepo.repository;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The part of a file a client asks for with a {@code Range} header (RFC 9110, section 14).
 *
 * @param first  the first byte, counted from 0
 * @param length how many bytes; 0 or less if the range starts behind the end of the file
 */
record ByteRange(long first, long length) {

    /** One range. A list of ranges may be answered with the whole file, which is what happens. */
    private static final Pattern SINGLE_RANGE = Pattern.compile("bytes=(\\d{0,18})-(\\d{0,18})");

    /**
     * @param header the {@code Range} header, may be {@code null}
     * @param size   the size of the file
     * @return empty if the whole file has to be sent
     */
    static Optional<ByteRange> parse(String header, long size) {
        Matcher range = SINGLE_RANGE.matcher(header == null ? "" : header.trim());
        if (!range.matches()) {
            return Optional.empty();
        }
        String first = range.group(1);
        String last = range.group(2);
        if (first.isEmpty()) {
            if (last.isEmpty()) {
                return Optional.empty();
            }
            // "bytes=-500" is the last 500 bytes.
            long length = Math.min(Long.parseLong(last), size);
            return Optional.of(new ByteRange(size - length, length));
        }
        long from = Long.parseLong(first);
        long to = last.isEmpty() ? size - 1 : Math.min(Long.parseLong(last), size - 1);
        if (!last.isEmpty() && Long.parseLong(last) < from) {
            return Optional.empty();
        }
        return Optional.of(new ByteRange(from, to - from + 1));
    }

    boolean isSatisfiable() {
        return length > 0;
    }

    /** The value of the {@code Content-Range} header for this part. */
    String contentRange(long size) {
        return isSatisfiable() ? "bytes %d-%d/%d".formatted(first, first + length - 1, size) : "bytes */" + size;
    }
}
