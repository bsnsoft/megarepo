package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.repository.RepositorySizes;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/** Repositories with nothing in them, for tests that are about something else. */
final class TestSizes {

    private TestSizes() {}

    static RepositorySizes empty() {
        var sizes = mock(RepositorySizes.class);
        lenient().when(sizes.current()).thenReturn(new RepositorySizes.Sizes(Map.of()));
        lenient().when(sizes.of(any())).thenReturn(new RepositorySizes.Size(0, 0, 0));
        return sizes;
    }
}
