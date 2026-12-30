package de.bsnsoft.megarepo.security.ldap;

import de.bsnsoft.megarepo.core.network.OutboundNetwork;

import javax.naming.CommunicationException;
import javax.naming.NamingException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** A directory whose entries have the password {@link #PASSWORD}. It finds them as a test says. */
final class TestDirectory extends LdapAuthenticationService {

    static final String PASSWORD = "directory-secret";
    static final UUID SERVER = UUID.randomUUID();

    /** What names have in common that are the same for it. */
    UnaryOperator<String> ignoring = name -> name.strip().replaceAll("\\s+", " ").toLowerCase();
    boolean answersQuestions = true;
    /** Whether an entry it finds says what it is called. */
    boolean tellsNames = true;
    int questions;

    private final List<LdapUserInfo> entries = new ArrayList<>();

    TestDirectory() {
        super(null, new OutboundNetwork());
    }

    LdapUserInfo add(String... names) {
        return add(Set.of(), names);
    }

    LdapUserInfo add(Set<String> groups, String... names) {
        var entry = new LdapUserInfo("cn=" + entries.size() + ",dc=example", List.of(names), "Jane Doe",
                "jane@example.com", groups, SERVER);
        entries.add(entry);
        return entry;
    }

    private List<LdapUserInfo> search(String name) {
        return entries.stream()
                .filter(entry -> entry.names().stream().anyMatch(own -> ignoring.apply(own).equals(ignoring.apply(name))))
                .map(entry -> tellsNames
                        ? entry
                        : new LdapUserInfo(entry.dn(), List.of(), entry.displayName(), entry.email(), entry.groups(), SERVER))
                .toList();
    }

    @Override
    public Optional<LdapUserInfo> authenticate(String username, String password) {
        return search(username).stream().findFirst().filter(entry -> PASSWORD.equals(password));
    }

    @Override
    public Standing lookUp(String username, UUID serverId) {
        return search(username).stream().findFirst()
                .map(entry -> new Standing(entry, entry.groups(), SERVER, false))
                .orElse(new Standing(null, Set.of(), SERVER, false));
    }

    @Override
    public Names namesOf(LdapUserInfo entry, Collection<String> names) throws NamingException {
        questions += names.size();
        if (!answersQuestions && !names.isEmpty()) {
            throw new CommunicationException("connection reset");
        }
        return new Names(
                names.stream()
                        .filter(name -> search(name).stream().map(LdapUserInfo::dn).toList().equals(List.of(entry.dn())))
                        .collect(Collectors.toSet()),
                names.stream().filter(name -> search(name).size() > 1).collect(Collectors.toSet()));
    }
}
