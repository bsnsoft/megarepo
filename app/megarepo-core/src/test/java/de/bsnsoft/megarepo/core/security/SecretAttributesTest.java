package de.bsnsoft.megarepo.core.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SecretAttributesTest {

    @Test
    void redactReplacesSecretsAtEveryDepth() {
        Map<String, Object> attributes = Map.of(
                "password", "s3cret-1",
                "proxy", Map.of(
                        "remoteUrl", "https://bob:s3cret-2@repo.example.com/maven2/",
                        "username", "bob",
                        "password", "s3cret-3",
                        "authentication", Map.of("username", "bob", "Password", "s3cret-4"),
                        "httpProxy", Map.of("host", "proxy.example.com", "port", 3128, "password", "s3cret-5"),
                        "blacklist", List.of("https://a@b")),
                "mirrors", List.of(Map.of("password", "s3cret-6")),
                "secretAccessKey", "s3cret-7");

        Map<String, Object> redacted = SecretAttributes.redact(attributes);

        assertThat(redacted.toString()).doesNotContain("s3cret");
        assertThat(redacted).isEqualTo(Map.of(
                "passwordSet", true,
                "proxy", Map.of(
                        "remoteUrl", "https://repo.example.com/maven2/",
                        "username", "bob",
                        "passwordSet", true,
                        "authentication", Map.of("username", "bob", "PasswordSet", true),
                        "httpProxy", Map.of("host", "proxy.example.com", "port", 3128, "passwordSet", true),
                        "blacklist", List.of("https://a@b")),
                "mirrors", List.of(Map.of("passwordSet", true)),
                "secretAccessKeySet", true));
    }

    @Test
    void redactCopesWithNullsAndIgnoresAStoredMarker() {
        var attributes = new HashMap<String, Object>();
        attributes.put("password", null);
        attributes.put("passwordSet", true);
        attributes.put("comment", null);
        attributes.put("list", Arrays.asList("a", null));

        Map<String, Object> redacted = SecretAttributes.redact(attributes);

        assertThat(redacted).containsEntry("passwordSet", false).containsEntry("comment", null).hasSize(3);
        assertThat(redacted.get("list")).isEqualTo(Arrays.asList("a", null));
    }

    @Test
    void containsSecretIgnoresEmptyValues() {
        assertThat(SecretAttributes.containsSecret(Map.of("proxy", Map.of("username", "a", "password", "")))).isFalse();
        assertThat(SecretAttributes.containsSecret(Map.of("proxy", Map.of("username", "a", "password", "x")))).isTrue();
        assertThat(SecretAttributes.containsSecret(null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "https://bob:pw@repo.example.com/a?b=c@d, https://repo.example.com/a?b=c@d",
        "https://token@repo.example.com,          https://repo.example.com",
        "https://bob:p@ss@repo.example.com/a,     https://repo.example.com/a",
        "https://repo.example.com/@scope/pkg,     https://repo.example.com/@scope/pkg",
        "https://repo.example.com:8443/a,         https://repo.example.com:8443/a",
        "not a url,                               not a url",
    })
    void withoutUserInfoTouchesOnlyTheAuthority(String url, String expected) {
        assertThat(SecretAttributes.withoutUserInfo(url)).isEqualTo(expected);
    }
}
