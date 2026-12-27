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
import java.util.stream.Collectors;

@Service
public class LdapAuthenticationService {

    private static final Logger log = LoggerFactory.getLogger(LdapAuthenticationService.class);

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
     * @param entry what the account belongs to, {@code null} if that is no longer there
     * @param groups the names of its groups, none if it is gone; {@code null} if groups are not
     *     mapped to roles, see {@link LdapUserInfo}
     */
    public record Standing(LdapUserInfo entry, Set<String> groups, UUID server) {}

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
            if (userDn == null) {
                return new Standing(null, mapsGroups(server) ? Set.of() : null, server.getId());
            }
            LdapUserInfo entry = extractUserInfo(ctx, server, username, userDn);
            return new Standing(entry, entry.groups(), server.getId());
        } finally {
            closeQuietly(ctx);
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
            while (found.size() < 2 && results.hasMore()) {
                found.add(results.next().getNameInNamespace());
            }
        } catch (SizeLimitExceededException e) {
            found.add("one more than the server is willing to say");
        } catch (PartialResultException e) {
            // All that this server has. The rest are references to others, which the entry is not from.
        }
        return found;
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
     * Verifies that a connection can be established to the given LDAP server.
     */
    public boolean verifyConnection(LdapServerEntity server) {
        try {
            LdapContext ctx = createContext(server);
            ctx.close();
            return true;
        } catch (NamingException e) {
            log.warn("LDAP connection verification failed for '{}': {}", server.getName(), e.getMessage());
            return false;
        }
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
        NamingEnumeration<SearchResult> results = search(ctx, server, username, 1);
        if (results.hasMore()) {
            SearchResult result = results.next();
            return result.getNameInNamespace();
        }
        return null;
    }

    private static NamingEnumeration<SearchResult> search(
            LdapContext ctx, LdapServerEntity server, String username, int limit) throws NamingException {
        String searchBase = server.getUserBaseDn() != null ? server.getUserBaseDn() : server.getSearchBase();
        String filter = "(&(objectClass=" + server.getUserObjectClass() + ")("
                + server.getUserIdAttribute() + "=" + escapeLdapFilter(username) + "))";

        SearchControls controls = new SearchControls();
        controls.setSearchScope(
                server.isUserSubtree() ? SearchControls.SUBTREE_SCOPE : SearchControls.ONELEVEL_SCOPE);
        controls.setReturningAttributes(new String[] {
            server.getUserIdAttribute(),
            server.getUserNameAttribute(),
            server.getUserEmailAttribute(),
            server.getUserMemberOfAttribute()
        });
        controls.setCountLimit(limit);

        return ctx.search(searchBase, filter, controls);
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
        Attributes attrs = ctx.getAttributes(userDn, new String[] {
            server.getUserIdAttribute(),
            server.getUserNameAttribute(),
            server.getUserEmailAttribute(),
            server.getUserMemberOfAttribute()
        });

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
            if (hasOnlyPartOf(userAttrs, server.getUserMemberOfAttribute())) {
                log.warn("{} has more groups than the LDAP server '{}' lists at once. The roles of its account stay as "
                        + "they are", userDn, server.getName());
                return null;
            }
            Attribute memberOfAttr = userAttrs.get(server.getUserMemberOfAttribute());
            if (memberOfAttr != null) {
                for (int i = 0; i < memberOfAttr.size(); i++) {
                    String groupDn = memberOfAttr.get(i).toString();
                    String groupName = extractCnFromDn(groupDn);
                    if (groupName != null) {
                        groups.add(groupName);
                    }
                }
            }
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
        String ownBase = isStatic ? server.getGroupBaseDn() : server.getUserBaseDn();
        String filter = isStatic
                ? "(objectClass=" + server.getGroupObjectClass() + ")"
                : "(" + server.getUserMemberOfAttribute() + "=*)";
        SearchControls controls = new SearchControls();
        controls.setSearchScope((isStatic ? server.isGroupSubtree() : server.isUserSubtree())
                ? SearchControls.SUBTREE_SCOPE
                : SearchControls.ONELEVEL_SCOPE);
        controls.setReturningAttributes(new String[] {"objectClass"});
        controls.setCountLimit(1);
        controls.setTimeLimit(server.getConnectionTimeout() * 1000);
        String reason = "it shows none at all";
        try {
            if (ctx.search(ownBase != null ? ownBase : server.getSearchBase(), filter, controls).hasMore()) {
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
     * Active Directory returns the first values of a long list as "memberOf;range=0-1499", and nothing
     * under the name that was asked for. That must not look like having no groups.
     */
    private static boolean hasOnlyPartOf(Attributes attributes, String name) throws NamingException {
        NamingEnumeration<String> ids = attributes.getIDs();
        while (ids.hasMore()) {
            if (ids.next().toLowerCase(Locale.ROOT).startsWith((name + ";range=").toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private Set<String> searchStaticGroups(
            LdapContext ctx, LdapServerEntity server, List<String> names, String userDn) throws NamingException {
        Set<String> groups = new HashSet<>();
        String groupSearchBase =
                server.getGroupBaseDn() != null ? server.getGroupBaseDn() : server.getSearchBase();

        String members = names.stream()
                .map(name -> server.getGroupMemberFormat().replace("${username}", name).replace("${dn}", userDn))
                .distinct()
                .map(member -> "(" + server.getGroupMemberAttribute() + "=" + escapeLdapFilter(member) + ")")
                .collect(Collectors.joining());

        String filter = "(&(objectClass=" + server.getGroupObjectClass() + ")(|" + members + "))";

        SearchControls controls = new SearchControls();
        controls.setSearchScope(
                server.isGroupSubtree() ? SearchControls.SUBTREE_SCOPE : SearchControls.ONELEVEL_SCOPE);
        controls.setReturningAttributes(new String[] {server.getGroupIdAttribute()});

        NamingEnumeration<SearchResult> results = ctx.search(groupSearchBase, filter, controls);
        while (results.hasMore()) {
            SearchResult result = results.next();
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

    private String extractCnFromDn(String dn) {
        if (dn == null || dn.isEmpty()) {
            return null;
        }
        for (String part : dn.split(",")) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase().startsWith("cn=")) {
                return trimmed.substring(3);
            }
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
