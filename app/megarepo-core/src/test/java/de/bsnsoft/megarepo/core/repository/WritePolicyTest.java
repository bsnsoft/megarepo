package de.bsnsoft.megarepo.core.repository;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WritePolicyTest {

    @Test
    void parse_acceptsTheSpellingOfNexus() {
        assertEquals(Optional.of(WritePolicy.ALLOW_ONCE), WritePolicy.parse("allow_once"));
        assertEquals(Optional.of(WritePolicy.DENY), WritePolicy.parse(" DENY "));
        assertEquals(Optional.empty(), WritePolicy.parse("READ_ONLY"));
        assertEquals(Optional.empty(), WritePolicy.parse(1));
        assertEquals(Optional.empty(), WritePolicy.parse(null));
    }

    @Test
    void of_withoutAReadableValue_allows() {
        assertEquals(WritePolicy.ALLOW, WritePolicy.of(null));
        assertEquals(WritePolicy.ALLOW, WritePolicy.of(Map.of()));
        assertEquals(WritePolicy.ALLOW, WritePolicy.of(Map.of("storage", "x")));
        assertEquals(WritePolicy.ALLOW, WritePolicy.of(Map.of("storage", Map.of("writePolicy", "?"))));
        assertEquals(WritePolicy.DENY, WritePolicy.of(Map.of("storage", Map.of("writePolicy", "DENY"))));
    }

    @Test
    void defaultFor_protectsReleases() {
        for (String format : new String[] {"maven2", "npm", "pypi", "nuget"}) {
            assertEquals(WritePolicy.ALLOW_ONCE, WritePolicy.defaultFor(format, Map.of()), format);
        }
        for (String format : new String[] {"raw", "docker", "other"}) {
            assertEquals(WritePolicy.ALLOW, WritePolicy.defaultFor(format, Map.of()), format);
        }
        assertEquals(WritePolicy.ALLOW,
                WritePolicy.defaultFor("maven2", Map.of("maven", Map.of("versionPolicy", "SNAPSHOT"))));
        assertEquals(WritePolicy.ALLOW_ONCE,
                WritePolicy.defaultFor("maven2", Map.of("maven", Map.of("versionPolicy", "RELEASE"))));
    }

    @Test
    void storeIn_replacesBothFormsAndKeepsTheRest() {
        assertEquals(
                Map.of("maven", Map.of("versionPolicy", "RELEASE"),
                        "storage", Map.of("writePolicy", "ALLOW_ONCE", "strict", true)),
                WritePolicy.ALLOW_ONCE.storeIn(Map.of(
                        "maven", Map.of("versionPolicy", "RELEASE"),
                        "writePolicy", "DENY",
                        "storage", Map.of("writePolicy", "ALLOW", "strict", true))));
    }
}
