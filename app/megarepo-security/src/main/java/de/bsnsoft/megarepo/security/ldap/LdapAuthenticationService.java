package de.bsnsoft.megarepo.security.ldap;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import de.bsnsoft.megarepo.core.network.OutboundNetwork;
import de.bsnsoft.megarepo.database.entity.LdapServerEntity;
import de.bsnsoft.megarepo.database.repository.LdapServerJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.naming.Context;
import javax.naming.InvalidNameException;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.PartialResultException;
import javax.naming.ServiceUnavailableException;
import javax.naming.SizeLimitExceededException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class LdapAuthenticationService {

    private static final Logger log = LoggerFactory.getLogger(LdapAuthenticationService.class);

    /** One of the capabilities a server names, see [MS-ADTS] 3.1.1.3.4.3.1. Samba names it as well. */
    private static final String ACTIVE_DIRECTORY = "1.2.840.113556.1.4.800";
    private static final Pattern RANGE = Pattern.compile(";range=(\\d+)-(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);
    private static final String ACCOUNT_CONTROL = "userAccountControl";
    private static final String ACCOUNT_EXPIRES = "accountExpires";

    private final LdapServerJpaRepository ldapServerRepository;

    /** Servers that have shown no groups not long ago. Not asked for them with every login. */
    private final Cache<UUID, Boolean> withoutGroups =
            CacheBuilder.newBuilder().expireAfterWrite(Duration.ofMinutes(5)).build();

    public LdapAuthenticationService(LdapServerJpaRepository ldapServerRepository, OutboundNetwork network) {
        this.ldapServerRepository = ldapServerRepository;
        LdapTlsSocketFactory.use(network);
    }

    /**
     * Attempts authentication against all enabled LDAP servers in sort order.
     * Returns the first successful match.
     *
     * <p>If a server fails to answer one of the questions, there is no match with it, even if it has
     * confirmed the password. Somebody whose groups are not known must not look like one who has none.
     *
     * <p>An empty password never reaches a server. A simple bind with a DN and no password
     * is an <em>unauthenticated</em> bind (RFC 4513, 5.1.2), which Active Directory and
     * others answer with success for any existing DN.
     */
    public Optional<LdapUserInfo> authenticate(String username, String password) {
        if (password == null || password.isEmpty()) {
            return Optional.empty();
        }

        List<LdapServerEntity> servers = ldapServerRepository.findAllByEnabledTrueOrderBySortOrder();
        if (servers.isEmpty()) {
            return Optional.empty();
        }

        for (LdapServerEntity server : servers) {
            try {
                Optional<LdapUserInfo> result = authenticateAgainstServer(server, username, password);
                if (result.isPresent()) {
                    return result;
                }
            } catch (Exception e) {
                log.warn("LDAP authentication failed against server '{}': {}", server.getName(), e.getMessage());
            }
        }

        return Optional.empty();
    }

    /**
     * What a server says today about an account that has logged in before.
     *
     * @param entry what the account belongs to, {@code null} if that is no longer there or must not
     *     be used, see {@code disabled}
     * @param groups the names of its groups, none if there is no entry; {@code null} if groups are
     *     not mapped to roles, see {@link LdapUserInfo}
     * @param disabled whether the entry is still there, but an administrator of the directory has
     *     disabled it, or it has expired
     */
    public record Standing(LdapUserInfo entry, Set<String> groups, UUID server, boolean disabled) {}

    /**
     * Asks about an account without its password. It is found in the way a login finds it: with the
     * service account in the settings of the server, or without one if the server allows that.
     *
     * @param serverId the server that has confirmed its password, {@code null} if that is not known
     * @throws NamingException if there is no answer
     */
    public Standing lookUp(String username, UUID serverId) throws NamingException {
        LdapServerEntity server = serverOf(serverId);
        LdapContext ctx = null;
        try {
            ctx = createContext(server);
            String userDn = searchForUser(ctx, server, username);
            if (userDn == null || isDisabled(ctx, userDn)) {
                return new Standing(null, mapsGroups(server) ? Set.of() : null, server.getId(), userDn != null);
            }
            LdapUserInfo entry = extractUserInfo(ctx, server, username, userDn);
            return new Standing(entry, entry.groups(), server.getId(), false);
        } finally {
            closeQuietly(ctx);
        }
    }

    /**
     * Whether nobody can log in with an entry of Active Directory, although it is there and still in
     * its groups. The server refuses its password then, but without one it has to be read. Other
     * directories do not have these attributes and return nothing for them.
     *
     * <p>An entry that is locked because of wrong passwords is not disabled: everybody can cause that,
     * and it passes.
     */
    private static boolean isDisabled(LdapContext ctx, String dn) throws NamingException {
        Attributes attributes = ctx.getAttributes(new LdapName(dn), new String[] {ACCOUNT_CONTROL, ACCOUNT_EXPIRES});
        boolean disabled = (number(attributes, ACCOUNT_CONTROL) & 0x2) != 0;
        // In steps of 100 ns since 1601. Two values stand for "never".
        long expires = number(attributes, ACCOUNT_EXPIRES);
        boolean expired = expires != 0 && expires != Long.MAX_VALUE
                && expires / 10_000 - 11_644_473_600_000L <= System.currentTimeMillis();
        return disabled || expired;
    }

    private static long number(Attributes attributes, String name) throws NamingException {
        Attribute attribute = attributes.get(name);
        try {
            return attribute == null || attribute.size() == 0 ? 0 : Long.parseLong(attribute.get().toString());
        } catch (NumberFormatException e) {
            return 0; // Something else of the same name.
        }
    }

    /**
     * What a server finds under some names.
     *
     * @param ofEntry   those that lead to the entry in question and to no other
     * @param ambiguous those that lead to several, so this one may be among them
     */
    public record Names(Set<String> ofEntry, Set<String> ambiguous) {}

    /**
     * Asks which of these names stand for an entry. The server alone knows whether "Jane Doe" and
     * "jane  doe" are the same for it.
     *
     * @throws NamingException if there is no answer for one of them
     */
    public Names namesOf(LdapUserInfo entry, Collection<String> names) throws NamingException {
        if (names.isEmpty()) {
            return new Names(Set.of(), Set.of());
        }
        LdapServerEntity server = serverOf(entry.server());
        LdapContext ctx = null;
        try {
            ctx = createContext(server);
            Set<String> ofEntry = new HashSet<>();
            Set<String> ambiguous = new HashSet<>();
            for (String name : names) {
                List<String> found = upToTwo(search(ctx, server, name, 2));
                if (found.size() > 1) {
                    ambiguous.add(name);
                } else if (found.contains(entry.dn())) {
                    ofEntry.add(name);
                }
            }
            return new Names(ofEntry, ambiguous);
        } finally {
            closeQuietly(ctx);
        }
    }

    private static List<String> upToTwo(NamingEnumeration<SearchResult> results) throws NamingException {
        List<String> found = new ArrayList<>();
        try {
            SearchResult result;
            while (found.size() < 2 && (result = next(results)) != null) {
                found.add(result.getNameInNamespace());
            }
        } catch (SizeLimitExceededException e) {
            found.add("one more than the server is willing to say");
        }
        return found;
    }

    /**
     * The next result, or {@code null} after the last one. References to other servers count as the
     * end, and JNDI reports them as an error. Active Directory adds some to every search from the root
     * of a domain, for its DNS zones and its configuration. What is on other servers is none of the
     * accounts and groups of this one.
     */
    private static SearchResult next(NamingEnumeration<SearchResult> results) throws NamingException {
        try {
            return results.hasMore() ? results.next() : null;
        } catch (PartialResultException e) {
            return null;
        }
    }

    /** Two directories can have different people of the same name, so it is never guessed. */
    private LdapServerEntity serverOf(UUID serverId) throws NamingException {
        List<LdapServerEntity> servers = ldapServerRepository.findAllByEnabledTrueOrderBySortOrder().stream()
                .filter(server -> serverId == null || serverId.equals(server.getId()))
                .toList();
        if (servers.size() != 1) {
            throw new ServiceUnavailableException(servers.isEmpty()
                    ? "the LDAP server it logged in through is disabled or no longer in the settings"
                    : "it is not known through which of %d LDAP servers it logged in".formatted(servers.size()));
        }
        return servers.getFirst();
    }

    private static boolean mapsGroups(LdapServerEntity server) {
        return server.isLdapGroupsAsRoles()
                && ("dynamic".equals(server.getGroupType()) || "static".equals(server.getGroupType()));
    }

    /**
     * What an administrator learns about the settings of a server.
     *
     * @param message the reason if they do not work, or what will not work with them; {@code null} if
     *     there is nothing to say
     */
    public record Verification(boolean success, String message) {}

    /** Connects, logs in, and looks for users and groups the way a login does. */
    public Verification verify(LdapServerEntity server) {
        LdapContext ctx = null;
        String step = "Cannot connect or log in";
        try {
            ctx = createContext(server);
            step = "Cannot search for users in '" + userBase(server) + "'";
            SearchResult user = next(ctx.search(new LdapName(userBase(server)), "(&(objectClass="
                    + server.getUserObjectClass() + ")(" + server.getUserIdAttribute() + "=*))",
                    controls(server.isUserSubtree(), 1, server.getUserIdAttribute())));
            if (user == null) {
                return new Verification(false, "The login works, but there is no user in '%s' with the object class '%s' "
                        .formatted(userBase(server), server.getUserObjectClass())
                        + "and the attribute '%s'. Check the user mapping, and whether the login may read the users"
                                .formatted(server.getUserIdAttribute()));
            }
            return new Verification(true, limitation(ctx, server, user.getNameInNamespace()));
        } catch (NamingException e) {
            log.warn("LDAP connection verification failed for '{}': {}", server.getName(), e.toString());
            return new Verification(false, step + ": " + reason(e));
        } finally {
            closeQuietly(ctx);
        }
    }

    /** What the settings do not achieve, although logins work. */
    private String limitation(LdapContext ctx, LdapServerEntity server, String anyUser) {
        withoutGroups.invalidate(server.getId());
        if (mapsGroups(server) && !seesGroups(ctx, server)) {
            return "It shows no groups, so nobody gets roles from them. Check the group mapping, and whether the login "
                    + "may read the groups";
        }
        try {
            Attribute capabilities = ctx.getAttributes(new LdapName(""), new String[] {"supportedCapabilities"})
                    .get("supportedCapabilities");
            boolean mayRead = ctx.getAttributes(new LdapName(anyUser), new String[] {ACCOUNT_CONTROL})
                    .get(ACCOUNT_CONTROL) != null;
            if (capabilities != null && capabilities.contains(ACTIVE_DIRECTORY) && !mayRead) {
                return "The login may not read '" + ACCOUNT_CONTROL + "'. Somebody whose account is disabled in Active "
                        + "Directory cannot log in, but a session that is open goes on";
            }
        } catch (NamingException e) {
            log.debug("The LDAP server '{}' does not say what it is: {}", server.getName(), e.getMessage());
        }
        return null;
    }

    /** The exceptions of JNDI say what went wrong in their cause, for example that a certificate is not trusted. */
    private static String reason(NamingException e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause == e ? e.getMessage() : e.getMessage() + " (" + cause.getMessage() + ")";
    }

    private Optional<LdapUserInfo> authenticateAgainstServer(
            LdapServerEntity server, String username, String password) throws NamingException {
        LdapContext ctx = null;
        try {
            ctx = createContext(server);

            String userDn = searchForUser(ctx, server, username);
            if (userDn == null) {
                return Optional.empty();
            }

            if (!verifyPasswordBind(server, userDn, password)) {
                return Optional.empty();
            }

            return Optional.of(extractUserInfo(ctx, server, username, userDn));
        } finally {
            closeQuietly(ctx);
        }
    }

    LdapContext createContext(LdapServerEntity server) throws NamingException {
        Hashtable<String, String> env = buildEnvironment(server);
        return new InitialLdapContext(env, null);
    }

    Hashtable<String, String> buildEnvironment(LdapServerEntity server) {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, buildLdapUrl(server));
        env.put("com.sun.jndi.ldap.connect.timeout", String.valueOf(server.getConnectionTimeout() * 1000));
        env.put("com.sun.jndi.ldap.read.timeout", String.valueOf(server.getConnectionTimeout() * 1000));

        String authScheme = server.getAuthScheme();
        if ("anonymous".equals(authScheme)) {
            env.put(Context.SECURITY_AUTHENTICATION, "none");
        } else {
            env.put(Context.SECURITY_AUTHENTICATION, authScheme);
            if (server.getAuthUsername() != null) {
                env.put(Context.SECURITY_PRINCIPAL, server.getAuthUsername());
            }
            if (server.getAuthPassword() != null) {
                env.put(Context.SECURITY_CREDENTIALS, server.getAuthPassword());
            }
        }

        if ("ldaps".equals(server.getProtocol())) {
            env.put(Context.SECURITY_PROTOCOL, "ssl");
            env.put("java.naming.ldap.factory.socket", LdapTlsSocketFactory.class.getName());
        }

        return env;
    }

    private String buildLdapUrl(LdapServerEntity server) {
        return server.getProtocol() + "://" + server.getHostname() + ":" + server.getPort();
    }

    String searchForUser(LdapContext ctx, LdapServerEntity server, String username) throws NamingException {
        SearchResult result = next(search(ctx, server, username, 1));
        return result == null ? null : result.getNameInNamespace();
    }

    /** The settings come from a form, where a field that is left empty is an empty text. */
    private static String userBase(LdapServerEntity server) {
        return isBlank(server.getUserBaseDn()) ? server.getSearchBase() : server.getUserBaseDn();
    }

    private static String groupBase(LdapServerEntity server) {
        return isBlank(server.getGroupBaseDn()) ? server.getSearchBase() : server.getGroupBaseDn();
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static SearchControls controls(boolean subtree, int limit, String... attributes) {
        SearchControls controls = new SearchControls();
        controls.setSearchScope(subtree ? SearchControls.SUBTREE_SCOPE : SearchControls.ONELEVEL_SCOPE);
        controls.setReturningAttributes(attributes);
        controls.setCountLimit(limit);
        return controls;
    }

    private static NamingEnumeration<SearchResult> search(
            LdapContext ctx, LdapServerEntity server, String username, int limit) throws NamingException {
        String filter = "(&(objectClass=" + server.getUserObjectClass() + ")("
                + server.getUserIdAttribute() + "=" + escapeLdapFilter(username) + "))";
        return ctx.search(new LdapName(userBase(server)), filter,
                controls(server.isUserSubtree(), limit, server.getUserIdAttribute()));
    }

    private boolean verifyPasswordBind(LdapServerEntity server, String userDn, String password) {
        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, buildLdapUrl(server));
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, userDn);
        env.put(Context.SECURITY_CREDENTIALS, password);
        env.put("com.sun.jndi.ldap.connect.timeout", String.valueOf(server.getConnectionTimeout() * 1000));
        env.put("com.sun.jndi.ldap.read.timeout", String.valueOf(server.getConnectionTimeout() * 1000));

        if ("ldaps".equals(server.getProtocol())) {
            env.put(Context.SECURITY_PROTOCOL, "ssl");
            env.put("java.naming.ldap.factory.socket", LdapTlsSocketFactory.class.getName());
        }

        try {
            LdapContext verifyCtx = new InitialLdapContext(env, null);
            verifyCtx.close();
            return true;
        } catch (NamingException e) {
            log.debug("Password bind verification failed for DN '{}': {}", userDn, e.getMessage());
            return false;
        }
    }

    LdapUserInfo extractUserInfo(LdapContext ctx, LdapServerEntity server, String username, String userDn)
            throws NamingException {
        // As a name, not as text: JNDI would take a slash, a quotation mark or a backslash in it apart.
        // The last one is optional, and there is no attribute without a name.
        Attributes attrs = ctx.getAttributes(new LdapName(userDn), Stream.of(
                        server.getUserIdAttribute(),
                        server.getUserNameAttribute(),
                        server.getUserEmailAttribute(),
                        server.getUserMemberOfAttribute())
                .filter(name -> !isBlank(name))
                .toArray(String[]::new));

        List<String> names = names(attrs, server.getUserIdAttribute(), userDn);
        String displayName =
                getAttributeValue(attrs, server.getUserNameAttribute(), names.isEmpty() ? username : names.getFirst());
        String email = getAttributeValue(attrs, server.getUserEmailAttribute(), "");

        Set<String> groups = server.isLdapGroupsAsRoles()
                ? extractGroups(ctx, server, names.isEmpty() ? List.of(username) : names, userDn, attrs)
                : null;

        return new LdapUserInfo(userDn, names, displayName, email, groups, server.getId());
    }

    /**
     * What the entry is called. If it has several names, the one in its DN comes first, or else the
     * first in the order of the alphabet: a server may return them in another order every time.
     */
    private static List<String> names(Attributes attrs, String nameAttribute, String dn) throws NamingException {
        List<String> names = new ArrayList<>(new TreeSet<>(texts(attrs.get(nameAttribute))));
        if (names.size() > 1) {
            LdapName path = new LdapName(dn);
            for (String name : texts(path.getRdn(path.size() - 1).toAttributes().get(nameAttribute))) {
                if (names.remove(name)) {
                    names.addFirst(name);
                }
            }
        }
        return List.copyOf(names);
    }

    private static List<String> texts(Attribute attribute) throws NamingException {
        List<String> texts = new ArrayList<>();
        for (int i = 0; attribute != null && i < attribute.size(); i++) {
            if (attribute.get(i) instanceof String text && !text.isBlank()) {
                texts.add(text);
            }
        }
        return texts;
    }

    private Set<String> extractGroups(
            LdapContext ctx,
            LdapServerEntity server,
            List<String> names,
            String userDn,
            Attributes userAttrs)
            throws NamingException {
        Set<String> groups = new HashSet<>();

        if ("dynamic".equals(server.getGroupType())) {
            List<String> memberOf = allValues(ctx, userDn, userAttrs, server.getUserMemberOfAttribute());
            if (memberOf == null) {
                log.warn("The LDAP server '{}' does not list all groups of {}. The roles of its account stay as they are",
                        server.getName(), userDn);
                return null;
            }
            memberOf.forEach(groupDn -> groups.add(extractCnFromDn(groupDn)));
        } else if ("static".equals(server.getGroupType())) {
            groups.addAll(searchStaticGroups(ctx, server, names, userDn));
        } else {
            return null; // Nobody has looked, so nothing is known.
        }

        return groups.isEmpty() && !seesGroups(ctx, server) ? null : groups;
    }

    /**
     * Whether the server shows any groups at all. If the account it is asked with has no right to see
     * them, many servers do not say so: they answer that there are none. For everybody who logs in
     * then, that would look like having left all groups.
     */
    private boolean seesGroups(LdapContext ctx, LdapServerEntity server) {
        if (withoutGroups.getIfPresent(server.getId()) != null) {
            return false;
        }
        boolean isStatic = "static".equals(server.getGroupType());
        String filter = isStatic
                ? "(objectClass=" + server.getGroupObjectClass() + ")"
                : "(" + server.getUserMemberOfAttribute() + "=*)";
        SearchControls controls =
                controls(isStatic ? server.isGroupSubtree() : server.isUserSubtree(), 1, "objectClass");
        controls.setTimeLimit(server.getConnectionTimeout() * 1000);
        String reason = "it shows none at all";
        try {
            String base = isStatic ? groupBase(server) : userBase(server);
            if (next(ctx.search(new LdapName(base), filter, controls)) != null) {
                return true;
            }
        } catch (NamingException e) {
            reason = e.getMessage();
        }
        withoutGroups.put(server.getId(), true);
        log.warn("The LDAP server '{}' does not say which groups there are: {}. Roles of LDAP accounts stay as they are. "
                + "Check the group settings, and whether the account in them may read the groups", server.getName(), reason);
        return false;
    }

    /**
     * All values of an attribute. Of a long list, Active Directory returns the first 1500 as
     * "memberOf;range=0-1499", and nothing under the name that was asked for. The others have to be
     * asked for, until a range ends with "*" ([MS-ADTS] 3.1.1.3.1.3.3).
     *
     * @param first what the server has returned when it was asked for the attribute
     * @return {@code null} if the server does not return the others. That must not look like the whole list
     */
    static List<String> allValues(LdapContext ctx, String dn, Attributes first, String name) throws NamingException {
        List<String> values = new ArrayList<>();
        Attribute part = partOf(first, name);
        if (part == null) {
            addTo(values, first.get(name));
            return values;
        }
        while (true) {
            addTo(values, part);
            Matcher range = RANGE.matcher(part.getID());
            if (!range.find()) {
                return null;
            }
            if (range.group(2).equals("*")) {
                return values;
            }
            int next = Integer.parseInt(range.group(2)) + 1;
            part = partOf(ctx.getAttributes(
                    new LdapName(dn), new String[] {name + ";range=" + next + "-*"}), name);
            if (part == null || !part.getID().contains("=" + next + "-")) {
                return null;
            }
        }
    }

    private static void addTo(List<String> values, Attribute attribute) throws NamingException {
        for (int i = 0; attribute != null && i < attribute.size(); i++) {
            values.add(attribute.get(i).toString());
        }
    }

    private static Attribute partOf(Attributes attributes, String name) throws NamingException {
        String prefix = (name + ";range=").toLowerCase(Locale.ROOT);
        NamingEnumeration<? extends Attribute> all = attributes.getAll();
        while (all.hasMore()) {
            Attribute attribute = all.next();
            if (attribute.getID().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                return attribute;
            }
        }
        return null;
    }

    private Set<String> searchStaticGroups(
            LdapContext ctx, LdapServerEntity server, List<String> names, String userDn) throws NamingException {
        Set<String> groups = new HashSet<>();
        String format = isBlank(server.getGroupMemberFormat()) ? "${dn}" : server.getGroupMemberFormat();
        String members = names.stream()
                .map(name -> format.replace("${username}", name).replace("${dn}", userDn))
                .distinct()
                .map(member -> "(" + server.getGroupMemberAttribute() + "=" + escapeLdapFilter(member) + ")")
                .collect(Collectors.joining());

        String filter = "(&(objectClass=" + server.getGroupObjectClass() + ")(|" + members + "))";

        NamingEnumeration<SearchResult> results = ctx.search(new LdapName(groupBase(server)), filter,
                controls(server.isGroupSubtree(), 0, server.getGroupIdAttribute()));
        for (SearchResult result = next(results); result != null; result = next(results)) {
            Attribute groupIdAttr = result.getAttributes().get(server.getGroupIdAttribute());
            if (groupIdAttr != null) {
                groups.add(groupIdAttr.get().toString());
            }
        }

        return groups;
    }

    private String getAttributeValue(Attributes attrs, String attrName, String defaultValue)
            throws NamingException {
        Attribute attr = attrs.get(attrName);
        if (attr != null && attr.size() > 0) {
            return attr.get().toString();
        }
        return defaultValue;
    }

    /**
     * The name of a group, without the backslashes a DN puts in front of commas and the like. In some
     * directories the attribute has the names themselves.
     */
    private static String extractCnFromDn(String dn) {
        try {
            for (Rdn part : new LdapName(dn).getRdns().reversed()) {
                if (part.getType().equalsIgnoreCase("cn")) {
                    return part.getValue().toString();
                }
            }
        } catch (InvalidNameException e) {
            log.debug("Not a DN: {}", dn);
        }
        return dn;
    }

    static String escapeLdapFilter(String input) {
        if (input == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(input.length());
        for (char c : input.toCharArray()) {
            switch (c) {
                case '\\' -> sb.append("\\5c");
                case '*' -> sb.append("\\2a");
                case '(' -> sb.append("\\28");
                case ')' -> sb.append("\\29");
                case '\0' -> sb.append("\\00");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private void closeQuietly(LdapContext ctx) {
        if (ctx != null) {
            try {
                ctx.close();
            } catch (NamingException e) {
                log.debug("Error closing LDAP context", e);
            }
        }
    }
}
