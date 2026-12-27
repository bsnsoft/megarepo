package de.bsnsoft.megarepo.repository.routing;

import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.format.FormatRequestHandler;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.RoutingRuleEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoutingRuleJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Decides which paths a proxy repository may ask its upstream for, for example to keep the names
 * of internal packages from being looked up at a public registry.
 *
 * <p>A rule has no effect by itself. It applies to the proxies that name it in
 * {@code attributes.proxy.routingRule}. A path it keeps back is treated as if the repository did
 * not exist for it: the cache is not asked either, a request to the repository itself is refused,
 * and a group goes on with its next member.
 *
 * <p>The patterns are compared with the whole path within the repository, with a slash in front,
 * as in Nexus.
 *
 * <p>A pattern that is broken or takes too long is left out, and the log says so. That can let a
 * request through that should have stayed inside. The alternative is that one bad pattern stops
 * every build, and an administrator cannot store such a pattern to begin with.
 */
@Service
public class RoutingRules implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(RoutingRules.class);

    /** The setting of a proxy repository, next to {@code remoteUrl}. */
    static final String ATTRIBUTE = "routingRule";

    private record Rule(String name, boolean allow, List<RoutingPattern> patterns, boolean broken) {}

    private final RoutingRuleJpaRepository ruleRepository;
    private final RepositoryJpaRepository repositories;

    private volatile Map<String, Rule> rules = Map.of();
    /** Problems that are in the log already. Every request would report them again. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    public RoutingRules(RoutingRuleJpaRepository ruleRepository, RepositoryJpaRepository repositories) {
        this.ruleRepository = ruleRepository;
        this.repositories = repositories;
    }

    @Override
    public void afterSingletonsInstantiated() {
        refresh();
        Map<String, List<String>> usage = usage();
        String unused = rules.keySet().stream()
                .filter(name -> !usage.containsKey(name)).sorted().collect(Collectors.joining(", "));
        if (!unused.isEmpty()) {
            log.warn("No repository uses these routing rules, so they have no effect: {}. Assign them in the settings "
                    + "of the proxy repositories they are meant for.", unused);
        }
    }

    /** Applies what is stored, also what another instance has changed. */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refresh() {
        var loaded = new HashMap<String, Rule>();
        ruleRepository.findAll().forEach(entity -> loaded.put(entity.getName(), read(entity)));
        rules = Map.copyOf(loaded);
        loaded.keySet().forEach(name -> reported.remove("missing " + name));
    }

    /**
     * @param path the path within the repository, as the client has sent it
     * @return the name of the rule that keeps this proxy from being asked for the path
     */
    public Optional<String> refusedBy(RepositoryConfig repository, FormatRequestHandler handler, String path) {
        return repository.type() == RepositoryType.PROXY && assignedTo(repository.attributes()).isPresent()
                ? refusedBy(repository, handler.routingPath(path))
                : Optional.empty();
    }

    /** @param routingPath see {@link FormatRequestHandler#routingPath} */
    public Optional<String> refusedBy(RepositoryConfig repository, String routingPath) {
        Optional<String> name = assignedTo(repository.attributes());
        if (repository.type() != RepositoryType.PROXY || name.isEmpty() || routingPath == null) {
            return Optional.empty();
        }
        Rule rule = find(name.get());
        if (rule == null) {
            if (reported.add("missing " + name.get())) {
                log.error("Repository '{}' uses the routing rule '{}', which does not exist. Nothing is kept back.",
                        repository.name(), name.get());
            }
            return Optional.empty();
        }
        return allows(rule, normalized(routingPath)) ? Optional.empty() : name;
    }

    private boolean allows(Rule rule, String path) {
        boolean undecided = rule.broken();
        for (RoutingPattern pattern : rule.patterns()) {
            switch (pattern.match(path)) {
                case MATCH -> {
                    return rule.allow();
                }
                case GAVE_UP -> {
                    undecided = true;
                    if (reported.add("slow " + rule.name() + " " + pattern)) {
                        log.error("The pattern '{}' of the routing rule '{}' takes too long, for example for '{}'. "
                                + "It is left out for such paths.", pattern, rule.name(), path);
                    }
                }
                case NO_MATCH -> { }
            }
        }
        return !rule.allow() || undecided;
    }

    /** A rule that was just created on another instance is not in memory yet. */
    private Rule find(String name) {
        Rule rule = rules.get(name);
        if (rule == null && !reported.contains("missing " + name)) {
            rule = ruleRepository.findById(name).map(this::read).orElse(null);
        }
        return rule;
    }

    private Rule read(RoutingRuleEntity entity) {
        var patterns = new ArrayList<RoutingPattern>();
        boolean broken = false;
        for (String expression : patternsOf(entity)) {
            try {
                patterns.add(RoutingPattern.of(expression));
            } catch (PatternSyntaxException e) {
                broken = true;
                if (reported.add("broken " + entity.getName() + " " + expression)) {
                    log.error("Leaving out the pattern '{}' of the routing rule '{}': {}",
                            expression, entity.getName(), e.getDescription());
                }
            }
        }
        return new Rule(entity.getName(), "ALLOW".equals(entity.getMode()), List.copyOf(patterns), broken);
    }

    /**
     * One spelling for one path. The upstream decodes the path as well, and would find
     * {@code com/ex%61mple} where a rule only saw something harmless.
     */
    private static String normalized(String path) {
        String decoded;
        try {
            decoded = UriUtils.decode(path, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            decoded = path;
        }
        String joined = Stream.of(decoded.split("/"))
                .filter(segment -> !segment.isEmpty() && !segment.equals("."))
                .collect(Collectors.joining("/", "/", ""));
        return decoded.endsWith("/") && joined.length() > 1 ? joined + "/" : joined;
    }

    // ---- Settings ----

    /** The rule a repository with these attributes uses. */
    public static Optional<String> assignedTo(Map<String, Object> attributes) {
        return attributes != null
                        && attributes.get("proxy") instanceof Map<?, ?> proxy
                        && proxy.get(ATTRIBUTE) instanceof String name
                        && !name.isBlank()
                ? Optional.of(name.trim())
                : Optional.empty();
    }

    /**
     * Keeps the rule of a proxy when a client updates it without mentioning the rule: that client
     * does not know the setting. {@code null} or an empty name takes the rule away.
     */
    public static Map<String, Object> keepAssignment(Map<String, Object> before, Map<String, Object> after) {
        Optional<String> rule = assignedTo(before);
        if (rule.isEmpty() || !(after.get("proxy") instanceof Map<?, ?> proxy) || proxy.containsKey(ATTRIBUTE)) {
            return after;
        }
        var changed = new HashMap<String, Object>();
        proxy.forEach((key, value) -> changed.put(String.valueOf(key), value));
        changed.put(ATTRIBUTE, rule.get());
        var result = new HashMap<>(after);
        result.put("proxy", changed);
        return result;
    }

    /** @throws ValidationException if a repository with this setting in its {@code proxy} block cannot use the rule */
    public void validateAssignment(Object setting) {
        if (setting == null || setting instanceof String blank && blank.isBlank()) {
            return;
        }
        RoutingRuleEntity rule = setting instanceof String name
                ? ruleRepository.findById(name.trim()).orElse(null)
                : null;
        if (rule == null) {
            throw new ValidationException("Routing rule not found: " + setting);
        }
        // It can be from a version that has stored anything.
        validatePatterns(patternsOf(rule));
    }

    /** @throws ValidationException if a rule with these patterns would not do what it says */
    public static void validatePatterns(List<String> patterns) {
        if (patterns.isEmpty()) {
            throw new ValidationException("A routing rule needs at least one pattern");
        }
        patterns.forEach(RoutingPattern::validate);
    }

    /** The names of the repositories that use a rule, by the name of the rule. */
    public Map<String, List<String>> usage() {
        var usage = new HashMap<String, List<String>>();
        repositories.findAll().forEach(repository -> assignedTo(repository.getAttributes())
                .ifPresent(rule -> usage.computeIfAbsent(rule, name -> new ArrayList<>()).add(repository.getName())));
        usage.values().forEach(names -> names.sort(null));
        return usage;
    }

    public static List<String> patternsOf(RoutingRuleEntity entity) {
        return entity.getMatchers() != null && entity.getMatchers().get("patterns") instanceof List<?> patterns
                ? patterns.stream().map(String::valueOf).toList()
                : List.of();
    }
}
