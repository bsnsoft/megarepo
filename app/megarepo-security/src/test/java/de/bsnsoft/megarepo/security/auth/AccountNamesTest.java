package de.bsnsoft.megarepo.security.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class AccountNamesTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "Jörg Groß", "JÖRG GROSS", "jorg gross", " Jörg  Groß ", "Jo\u0308rg Groß", "J\u00f6rg\u00a0Gro\u00df",
        "Jörg\tGroß", "Jörg\u200b Groß", "Jö\u00adrg Groß", "\uff2aörg Groß", "JörgGroß"
    })
    @DisplayName("spellings that a directory may take for one name are the same")
    void same(String spelling) {
        assertThat(AccountNames.comparable(spelling)).isEqualTo("jorggross");
        assertThat(AccountNames.comparable(AccountNames.comparable(spelling))).isEqualTo("jorggross");
    }

    @Test
    @DisplayName("everything else tells names apart")
    void different() {
        assertThat(AccountNames.comparable("max.muster")).isNotEqualTo(AccountNames.comparable("maxmuster"));
        assertThat(AccountNames.comparable("max-1")).isNotEqualTo(AccountNames.comparable("max-2"));
        assertThat(AccountNames.comparable("I\u0130\u0131i")).as("whatever the language of the server").isEqualTo("iiii");
        assertThat(AccountNames.comparable(" ")).isEmpty();
    }
}
