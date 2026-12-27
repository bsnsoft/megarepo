package de.bsnsoft.megarepo.security.auth;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Compares names of accounts the way a directory may do.
 *
 * <p>MegaRepo knows an account by its name, letter by letter. A directory finds an entry under many
 * spellings of its name: LDAP ignores case, spaces at the ends, repeated spaces, invisible
 * characters and the form of Unicode (RFC 4518), and Active Directory accents as well. What exactly
 * depends on the server and on the attribute.
 */
public final class AccountNames {

    /** Accents, once they are characters of their own; invisible characters; spaces. */
    private static final Pattern IGNORED = Pattern.compile("[\\p{M}\\p{C}\\p{Z}\\s\\x{FFFC}]+");

    private AccountNames() {}

    /**
     * The same for all names that a directory might take for one. It is the same for some that it does
     * not, so two accounts are never treated as one because of this alone: it says which accounts are
     * worth a question to the directory.
     */
    public static String comparable(String name) {
        // Upper case first: only that way "ß" and "SS" become the same.
        String folded = decomposed(name).toUpperCase(Locale.ROOT).toLowerCase(Locale.ROOT);
        return IGNORED.matcher(decomposed(folded)).replaceAll("");
    }

    private static String decomposed(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKD);
    }
}
