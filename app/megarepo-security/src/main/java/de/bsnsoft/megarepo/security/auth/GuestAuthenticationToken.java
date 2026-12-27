package de.bsnsoft.megarepo.security.auth;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * A caller without an account, let in because anonymous access is switched on.
 *
 * <p>Extends {@link AnonymousAuthenticationToken} because that is how Spring
 * Security tells "somebody" from "nobody": {@code authenticated()} rejects it, and
 * the rejection is answered with a 401 challenge instead of a 403, so a client that
 * does have credentials gets to send them. The guest used to be a
 * {@code UsernamePasswordAuthenticationToken}, which passed every
 * {@code authenticated()} rule — uploads and deletes included.
 *
 * <p>What the guest may do is granted by {@link #READ_AUTHORITY}, which
 * {@code SecurityConfig} accepts on repository reads and nowhere else.
 */
public final class GuestAuthenticationToken extends AnonymousAuthenticationToken {

    private static final long serialVersionUID = 1L;

    /** Not a {@code ROLE_}, so no role an administrator defines can carry it. */
    public static final String READ_AUTHORITY = "GUEST_READ";

    /**
     * Names that never stand for an account: the seeded user of anonymous access,
     * and the principal Spring Security gives to a request without credentials.
     */
    private static final Set<String> GUEST_NAMES = Set.of("anonymous", "anonymousUser");

    public GuestAuthenticationToken(String userId, Collection<? extends GrantedAuthority> roles) {
        super("megarepo-guest", userId, withReadAuthority(roles));
    }

    /**
     * Whether this name is the guest even when it comes with a password or a token.
     *
     * <p>Another account that anonymous access has been pointed at is not: whoever
     * logs in to it knows its password, which makes them a real user of it.
     */
    public static boolean isGuestName(String userId) {
        return userId != null && GUEST_NAMES.contains(userId);
    }

    private static List<GrantedAuthority> withReadAuthority(Collection<? extends GrantedAuthority> roles) {
        List<GrantedAuthority> authorities = new ArrayList<>(roles);
        authorities.add(new SimpleGrantedAuthority(READ_AUTHORITY));
        return authorities;
    }
}
