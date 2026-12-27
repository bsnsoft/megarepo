package de.bsnsoft.megarepo.repository.routing;

import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.core.repository.RepositoryConfig;
import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.entity.RoutingRuleEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.database.repository.RoutingRuleJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RoutingRulesTest {

    private static final String EXPLODES = "/(.*a){12}b";

    private final List<RoutingRuleEntity> stored = new ArrayList<>();
    private final RoutingRuleJpaRepository ruleRepository = mock(RoutingRuleJpaRepository.class);
    private final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
    private final RoutingRules rules = new RoutingRules(ruleRepository, repositories);

    RoutingRulesTest() {
        when(ruleRepository.findAll()).thenAnswer(call -> List.copyOf(stored));
        when(ruleRepository.findById(any())).thenAnswer(call ->
                stored.stream().filter(rule -> rule.getName().equals(call.getArgument(0))).findFirst());
    }

    private void rule(String mode, String... patterns) {
        stored.removeIf(rule -> rule.getName().equals("rule"));
        var entity = new RoutingRuleEntity();
        entity.setName("rule");
        entity.setMode(mode);
        entity.setMatchers(Map.of("patterns", List.of(patterns)));
        stored.add(entity);
        rules.refresh();
    }

    private static RepositoryConfig repository(RepositoryType type, Object rule) {
        var proxy = new HashMap<String, Object>(Map.of("remoteUrl", "https://repo.example/"));
        proxy.put("routingRule", rule);
        return new RepositoryConfig(UUID.randomUUID(), "repo", "raw", type, true, "default", Map.of("proxy", proxy));
    }

    private boolean asksUpstream(String path) {
        return rules.refusedBy(repository(RepositoryType.PROXY, "rule"), path).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "BLOCK, com/acme/app/1.0/app-1.0.jar,  false",
        "BLOCK, org/other/1.0/other-1.0.jar,   true",
        "ALLOW, com/acme/app/1.0/app-1.0.jar,  true",
        "ALLOW, org/other/1.0/other-1.0.jar,   false",
        "BLOCK, not/com/acme/app.jar,          true", // the whole path, not a part of it
    })
    @DisplayName("BLOCK keeps back what matches, ALLOW everything else")
    void modes(String mode, String path, boolean asked) {
        rule(mode, "/net/.*", "/com/acme/.*");
        assertThat(asksUpstream(path)).isEqualTo(asked);
    }

    @ParameterizedTest
    @ValueSource(strings = {"com/%61cme/app.jar", "com//acme/app.jar", "com/./acme/app.jar", "/com/acme/app.jar"})
    @DisplayName("another spelling of a path does not get around a rule")
    void spellings(String path) {
        rule("BLOCK", "/com/acme/.*");
        assertThat(asksUpstream(path)).isFalse();
    }

    @Test
    @DisplayName("a rule applies to the proxies that name it, and to nothing else")
    void assignment() {
        rule("BLOCK", ".*");
        assertThat(rules.refusedBy(repository(RepositoryType.PROXY, "rule"), "a")).contains("rule");
        assertThat(rules.refusedBy(repository(RepositoryType.PROXY, null), "a")).isEmpty();
        assertThat(rules.refusedBy(repository(RepositoryType.PROXY, " "), "a")).isEmpty();
        assertThat(rules.refusedBy(repository(RepositoryType.HOSTED, "rule"), "a")).isEmpty();
        // Answered here, without the upstream.
        assertThat(rules.refusedBy(repository(RepositoryType.PROXY, "rule"), (String) null)).isEmpty();
    }

    @Test
    @Timeout(10)
    @DisplayName("a pattern that explodes costs milliseconds, and does not decide")
    void slowPattern() {
        String path = "a".repeat(5_000);
        rule("BLOCK", EXPLODES, "/internal/.*");
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            assertThat(asksUpstream(path)).isTrue();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(asksUpstream("internal/a")).isFalse();

        rule("ALLOW", EXPLODES);
        assertThat(asksUpstream(path)).isTrue();
        assertThat(asksUpstream("aaaaaaaaaaaab")).isTrue();
        assertThat(asksUpstream("other")).isFalse();
    }

    @Test
    @DisplayName("a pattern that needs too much stack does not decide either")
    void deepPattern() {
        rule("BLOCK", "/(a|b)*c");
        assertThat(asksUpstream("ab".repeat(20_000))).isTrue();
        assertThat(asksUpstream("ababc")).isFalse();
    }

    @Test
    @DisplayName("a pattern that is no regular expression is left out, the others count")
    void brokenPattern() {
        rule("BLOCK", "/(unclosed", "/com/acme/.*");
        assertThat(asksUpstream("com/acme/a")).isFalse();
        assertThat(asksUpstream("org/other")).isTrue();

        rule("ALLOW", "/(unclosed");
        assertThat(asksUpstream("org/other")).isTrue();
    }

    @Test
    @DisplayName("a rule another instance has just created is found, one that is missing looked up once")
    void unknownRule() {
        assertThat(asksUpstream("a")).isTrue();
        assertThat(asksUpstream("a")).isTrue();
        verify(ruleRepository, times(1)).findById("rule");

        rule("BLOCK", "/a");
        assertThat(asksUpstream("a")).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
        "/(unclosed; not a regular expression",
        "com/acme/.*; starts with a slash",
        "^com/acme/.*; starts with a slash",
        "/(.*a){12}b; takes too long",
        "'';must not be empty",
    })
    @DisplayName("what would not work is not stored, and the message says why")
    void validation(String pattern, String reason) {
        assertThatThrownBy(() -> RoutingRules.validatePatterns(List.of("/ok/.*", pattern)))
                .isInstanceOf(ValidationException.class).hasMessageContaining(reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "/com/acme/.*", "^/com/acme/.*$", ".*-SNAPSHOT/.*", "(?!/com/acme/).*", "(/com|/org)/acme/.*", "[/]x",
        "com/acme/.*|/com/acme/.*", ".*/(foo|bar)-[0-9.]+[.](jar|pom)", "(?i)/com/ACME/.*"})
    @DisplayName("ordinary patterns are accepted")
    void ordinaryPatterns(String pattern) {
        assertThatCode(() -> RoutingRules.validatePatterns(List.of(pattern))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a rule from before 0.12.0 that cannot work cannot be assigned")
    void validateAssignment() {
        rule("BLOCK", "com/acme/.*");
        assertThatThrownBy(() -> rules.validateAssignment("rule")).hasMessageContaining("starts with a slash");
        assertThatThrownBy(() -> rules.validateAssignment("other")).hasMessageContaining("not found: other");
        assertThatThrownBy(() -> rules.validateAssignment(7)).isInstanceOf(ValidationException.class);
        rule("BLOCK", "/com/acme/.*");
        rules.validateAssignment("rule");
        rules.validateAssignment("");
        rules.validateAssignment(null);
    }

    @Test
    @DisplayName("a client that does not know the setting does not take the rule away")
    void keepAssignment() {
        Map<String, Object> before = repository(RepositoryType.PROXY, "rule").attributes();
        Map<String, Object> silent = Map.of("proxy", Map.of("remoteUrl", "https://new.example/"));

        Map<String, Object> kept = RoutingRules.keepAssignment(before, silent);
        assertThat(RoutingRules.assignedTo(kept)).contains("rule");
        assertThat(kept.get("proxy").toString()).contains("https://new.example/");

        assertThat(RoutingRules.assignedTo(RoutingRules.keepAssignment(
                before, repository(RepositoryType.PROXY, null).attributes()))).isEmpty();
        assertThat(RoutingRules.keepAssignment(silent, silent)).isSameAs(silent);
    }

    @Test
    void usage() {
        when(repositories.findAll()).thenReturn(List.of(entity("b", "rule"), entity("a", "rule"), entity("c", null)));
        assertThat(rules.usage()).isEqualTo(Map.of("rule", List.of("a", "b")));
    }

    private static RepositoryEntity entity(String name, String rule) {
        var entity = new RepositoryEntity();
        entity.setName(name);
        entity.setAttributes(repository(RepositoryType.PROXY, rule).attributes());
        return entity;
    }
}
