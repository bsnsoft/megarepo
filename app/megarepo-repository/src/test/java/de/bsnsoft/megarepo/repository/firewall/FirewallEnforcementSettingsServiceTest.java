package de.bsnsoft.megarepo.repository.firewall;

import de.bsnsoft.megarepo.database.entity.FirewallEnforcementSettingsEntity;
import de.bsnsoft.megarepo.database.repository.FirewallEnforcementSettingsJpaRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FirewallEnforcementSettingsServiceTest {

    @Test
    @DisplayName("what is old is decided by the clock that also says when an artifact was stored")
    void theWatermarkIsTheTimeOfTheDatabase() {
        Instant behind = Instant.now().minus(Duration.ofMinutes(3));
        var entity = new FirewallEnforcementSettingsEntity();
        var repository = mock(FirewallEnforcementSettingsJpaRepository.class);
        when(repository.findById(any())).thenReturn(Optional.of(entity));
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(repository.now()).thenReturn(behind);
        var service = new FirewallEnforcementSettingsService(repository, FirewallEnforcementProperties.defaults());

        service.save(true, "admin");

        assertThat(entity.getEnforcingSince()).isEqualTo(behind);
        assertThat(service.enforcingSince()).isEqualTo(behind);
    }
}
