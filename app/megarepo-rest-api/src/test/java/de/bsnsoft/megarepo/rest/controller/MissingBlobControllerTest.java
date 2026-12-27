package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.database.entity.RepositoryEntity;
import de.bsnsoft.megarepo.database.repository.RepositoryJpaRepository;
import de.bsnsoft.megarepo.repository.MissingBlobs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MissingBlobControllerTest {

    private final MissingBlobs missingBlobs = mock(MissingBlobs.class);
    private final RepositoryJpaRepository repositories = mock(RepositoryJpaRepository.class);
    private final MissingBlobController controller = new MissingBlobController(missingBlobs, repositories);

    @Test
    @DisplayName("the token of one response continues the check in the next request")
    void continues() {
        UUID repositoryId = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        var repository = new RepositoryEntity();
        repository.setId(repositoryId);
        when(repositories.findByName("docker-hosted")).thenReturn(Optional.of(repository));
        when(missingBlobs.find(repositoryId, null)).thenReturn(new MissingBlobs.Result(List.of(), 500, next));
        when(missingBlobs.find(repositoryId, next)).thenReturn(new MissingBlobs.Result(List.of(), 7, null));

        var first = controller.list("docker-hosted", null);
        var second = controller.list("docker-hosted", first.continuationToken());

        assertThat(first.checked()).isEqualTo(500);
        assertThat(second.checked()).isEqualTo(7);
        assertThat(second.continuationToken()).isNull();
    }

    @Test
    @DisplayName("an unknown repository or token is an error, not an empty list that looks like good news")
    void refusesNonsense() {
        assertThatThrownBy(() -> controller.list("unknown", null)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> controller.list(null, "abc")).isInstanceOf(ValidationException.class);
    }
}
