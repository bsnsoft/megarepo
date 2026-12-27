package de.bsnsoft.megarepo.security.auth;

import de.bsnsoft.megarepo.database.entity.InstanceSecretEntity;
import de.bsnsoft.megarepo.database.repository.InstanceSecretJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Which secret signs the tokens. The one property that matters is that it is never a
 * value somebody can read in the public source, and that an installation whose
 * operator configured nothing — or one of our placeholders — still starts and keeps
 * its sessions over a restart.
 */
@ExtendWith(OutputCaptureExtension.class)
class JwtSigningSecretTest {

    private static final String OWN_SECRET = "an-operators-own-secret-of-reasonable-length";

    /** What the {@code instance_secrets} table does, including "the first one wins". */
    private final Map<String, String> table = new HashMap<>();

    private final InstanceSecretJpaRepository secrets = mock(InstanceSecretJpaRepository.class);

    @BeforeEach
    void setUp() {
        lenient().when(secrets.insertIfAbsent(anyString(), anyString()))
                .thenAnswer(call -> table.putIfAbsent(call.getArgument(0), call.getArgument(1)) == null ? 1 : 0);
        lenient().when(secrets.findById(anyString())).thenAnswer(call -> {
            String name = call.getArgument(0);
            return Optional.ofNullable(table.get(name)).map(value -> {
                InstanceSecretEntity entity = new InstanceSecretEntity();
                entity.setName(name);
                entity.setValue(value);
                return entity;
            });
        });
    }

    @Test
    @DisplayName("a secret of the operator's own is used as it is and nothing is stored")
    void configuredSecretWins(CapturedOutput output) {
        assertThat(new JwtSigningSecret(OWN_SECRET, secrets).value()).isEqualTo(OWN_SECRET);

        verifyNoInteractions(secrets);
        assertThat(output).doesNotContain("megarepo.security.jwt.secret").doesNotContain(OWN_SECRET);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("without a setting a random secret is generated and stored")
    void generatesWhenNotSet(String configured, CapturedOutput output) {
        String secret = new JwtSigningSecret(configured, secrets).value();

        assertThat(secret).hasSizeGreaterThanOrEqualTo(JwtSigningSecret.RECOMMENDED_BYTES);
        assertThat(table).containsExactly(Map.entry(JwtSigningSecret.SECRET_NAME, secret));
        assertThat(output).doesNotContain("megarepo.security.jwt.secret").doesNotContain(secret);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "change-me-in-production",
        "changeme-jwt-secret",
        "CHANGE-ME-generate-with-openssl-rand-base64-48",
        "your-secret-here",
        "your-secure-random-secret",
        " change-me-in-production\n"
    })
    @DisplayName("a placeholder from the documentation counts as not set, and cannot forge a token")
    void placeholderIsReplaced(String placeholder, CapturedOutput output) {
        JwtSigningSecret signingSecret = new JwtSigningSecret(placeholder, secrets);

        assertThat(signingSecret.value()).isEqualTo(table.get(JwtSigningSecret.SECRET_NAME));
        assertThat(output).contains("megarepo.security.jwt.secret is set to a placeholder");
        assertThat(output).doesNotContain(signingSecret.value());

        String forged = adminToken(provider(placeholder));
        assertThat(provider(signingSecret).validateToken(forged)).isFalse();
    }

    @Test
    @DisplayName("a restart keeps the generated secret, so sessions survive it")
    void restartKeepsSessions() {
        String token = adminToken(provider(new JwtSigningSecret("", secrets)));

        assertThat(provider(new JwtSigningSecret("", secrets)).validateToken(token)).isTrue();
        // Same when the placeholder is removed from the configuration in between.
        assertThat(provider(new JwtSigningSecret("change-me-in-production", secrets)).validateToken(token)).isTrue();
    }

    @Test
    @DisplayName("two installations do not end up with the same secret")
    void secretsAreRandom() {
        String first = new JwtSigningSecret("", secrets).value();
        table.clear();

        assertThat(new JwtSigningSecret("", secrets).value()).isNotEqualTo(first);
    }

    @Test
    @DisplayName("an instance that loses the race uses the secret of the one that won")
    void usesTheStoredSecretNotTheGeneratedOne() {
        table.put(JwtSigningSecret.SECRET_NAME, "stored-by-the-other-instance");

        assertThat(new JwtSigningSecret("", secrets).value()).isEqualTo("stored-by-the-other-instance");
    }

    @Test
    @DisplayName("a short secret keeps working, with a warning that does not quote it")
    void shortSecretStillWorks(CapturedOutput output) {
        JwtSigningSecret signingSecret = new JwtSigningSecret("too-short", secrets);

        assertThat(signingSecret.value()).isEqualTo("too-short");
        verifyNoInteractions(secrets);
        assertThat(output).contains("megarepo.security.jwt.secret is shorter").doesNotContain("too-short");

        // Tokens issued before the update stay valid.
        String token = adminToken(provider("too-short"));
        assertThat(provider(signingSecret).validateToken(token)).isTrue();
    }

    private static JwtTokenProvider provider(String secret) {
        return new JwtTokenProvider(secret, Duration.ofMinutes(5));
    }

    private static JwtTokenProvider provider(JwtSigningSecret secret) {
        return new JwtTokenProvider(secret, Duration.ofMinutes(5));
    }

    private static String adminToken(JwtTokenProvider provider) {
        Instant now = Instant.now();
        return provider.generateAccessToken("admin", Set.of("nx-admin"), null, now, null, now.plusSeconds(300));
    }
}
