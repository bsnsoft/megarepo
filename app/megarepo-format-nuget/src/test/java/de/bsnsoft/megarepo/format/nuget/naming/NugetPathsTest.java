package de.bsnsoft.megarepo.format.nuget.naming;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NugetPathsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "v3-flatcontainer/my.pkg/1.0.0-beta/my.pkg.1.0.0-beta.nupkg",
            "v3-flatcontainer/My.Pkg/1.0.0-Beta/My.Pkg.1.0.0-Beta.nupkg",
            "v3-flatcontainer/My.Pkg/1.0-Beta/My.Pkg.1.0-Beta.nupkg",
            "v3-flatcontainer/my.pkg/1.0.0.0-beta/my.pkg.1.0.0-beta.nupkg",
            "v3-flatcontainer/my.pkg/1.0.0-beta+7/my.pkg.1.0.0-beta+7.nupkg",
            "v3-flatcontainer/my.pkg/1.0.0-beta%2B7/my.pkg.1.0.0-beta%2b7.nupkg",
            "v3-flatcontainer/%4Dy%2Epkg/1.0.0-beta/my.pkg.1.0.0-beta.nupkg",
            "/v3-flatcontainer/my.pkg//1.0.0-beta/my.pkg.1.0.0-beta.nupkg",
    })
    void everySpellingOfAPackageIsTheSamePath(String path) {
        assertEquals("v3-flatcontainer/my.pkg/1.0.0-beta/my.pkg.1.0.0-beta.nupkg", NugetPaths.canonical(path));
    }

    @ParameterizedTest
    @CsvSource({
            "v3-flatcontainer/My.Pkg/index.json,           v3-flatcontainer/my.pkg/index.json",
            "v3-flatcontainer/My.Pkg/1.0/My.Pkg.nuspec,    v3-flatcontainer/my.pkg/1.0.0/my.pkg.nuspec",
            "v3-flatcontainer/My.Pkg/1.0/icon,             v3-flatcontainer/my.pkg/1.0.0/icon",
            "v3/registrations/My.Pkg/index.json,           v3/registrations/my.pkg/index.json",
            "v3/registrations/My.Pkg/1.0-RC.json,          v3/registrations/my.pkg/1.0.0-rc.json",
            "v3/registrations/My.Pkg/page/1.0.0/2.0.0.json, v3/registrations/my.pkg/page/1.0.0/2.0.0.json",
            "api/v2/package/My.Pkg/1.0+7,                  api/v2/package/my.pkg/1.0.0",
    })
    void otherPathsOfAPackage(String path, String canonical) {
        assertEquals(canonical, NugetPaths.canonical(path));
    }

    /** What is served must be what the directory says, or the firewall would judge something else. */
    @Test
    void aFileOfAnotherVersionStaysOne() {
        assertEquals("v3-flatcontainer/my.pkg/1.0.0/my.pkg.2.0.nupkg",
                NugetPaths.canonical("v3-flatcontainer/my.pkg/1.0/My.Pkg.2.0.nupkg"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "index.json", "api/v2/package", "v3/search", "$metadata",
            "Packages(Id='My.Pkg',Version='1.0')", "v3-flatcontainer/%zz/index.json"})
    void everythingElseIsLeftAlone(String path) {
        assertEquals(path, NugetPaths.canonical(path));
    }
}
