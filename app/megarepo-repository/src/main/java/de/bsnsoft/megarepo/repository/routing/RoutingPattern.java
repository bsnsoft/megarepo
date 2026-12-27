package de.bsnsoft.megarepo.repository.routing;

import de.bsnsoft.megarepo.core.exception.ValidationException;

import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A regular expression that gives up. Some expressions take longer than the age of the universe
 * for some inputs, {@code (.*a){12}b} for a long run of {@code a} for example, and a request waits
 * for the answer. So the number of characters they may look at is limited.
 */
final class RoutingPattern {

    enum Result { MATCH, NO_MATCH, GAVE_UP }

    /** A few milliseconds. {@code .*foo.*bar.*} on a path of 200 characters needs some thousand. */
    private static final int MAX_STEPS = 1_000_000;

    private static final int MAX_LENGTH = 1_000;

    /** Starts with something else than "/" and has no alternative that may do better. */
    private static final Pattern NEVER_MATCHES = Pattern.compile("\\^?[\\w@%-][^|]*");

    /** Long paths of the kinds that make careless expressions explode. */
    private static final List<String> PROBES = List.of(
            "/" + "a".repeat(200) + "!",
            "/" + "a/".repeat(100) + "!",
            "/" + "a-1.".repeat(50) + "!",
            "/com/example/" + "0".repeat(200) + "/!");

    private final Pattern pattern;

    private RoutingPattern(Pattern pattern) {
        this.pattern = pattern;
    }

    /** @throws PatternSyntaxException if it is no regular expression */
    static RoutingPattern of(String expression) {
        return new RoutingPattern(Pattern.compile(expression));
    }

    /** @throws ValidationException with an explanation, if it should not be stored */
    static void validate(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new ValidationException("A pattern must not be empty");
        }
        if (expression.length() > MAX_LENGTH) {
            throw new ValidationException("A pattern must not be longer than " + MAX_LENGTH + " characters");
        }
        RoutingPattern pattern;
        try {
            pattern = of(expression);
        } catch (PatternSyntaxException e) {
            throw new ValidationException("'%s' is not a regular expression: %s"
                    .formatted(expression, e.getDescription()));
        }
        if (NEVER_MATCHES.matcher(expression).matches()) {
            throw new ValidationException(("'%s' never matches: it is compared with the whole path, and that starts "
                    + "with a slash, as in /com/example/.*").formatted(expression));
        }
        if (PROBES.stream().anyMatch(probe -> pattern.match(probe) == Result.GAVE_UP)) {
            throw new ValidationException(("'%s' takes too long for some paths. Repetitions within repetitions, "
                    + "such as (.*a)+, are the usual reason").formatted(expression));
        }
    }

    /** Whether the whole path matches. */
    Result match(String path) {
        try {
            return pattern.matcher(new Limited(path, new int[] {MAX_STEPS})).matches() ? Result.MATCH : Result.NO_MATCH;
        } catch (GaveUp | StackOverflowError e) {
            return Result.GAVE_UP; // Alternatives within repetitions need stack instead of time.
        }
    }

    @Override
    public String toString() {
        return pattern.pattern();
    }

    private static final class GaveUp extends RuntimeException {
        private static final GaveUp INSTANCE = new GaveUp();

        private GaveUp() {
            super("Too many steps", null, false, false);
        }
    }

    /** The matcher reads every character through this, each time it comes back to it. */
    private record Limited(String text, int[] stepsLeft) implements CharSequence {
        @Override
        public char charAt(int index) {
            if (--stepsLeft[0] < 0) {
                throw GaveUp.INSTANCE;
            }
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new Limited(text.substring(start, end), stepsLeft);
        }

        @Override
        public String toString() {
            return text;
        }
    }
}
