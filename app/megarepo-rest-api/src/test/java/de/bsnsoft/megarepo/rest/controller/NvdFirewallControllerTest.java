package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.database.entity.NvdFirewallSettingsEntity;
import de.bsnsoft.megarepo.database.repository.NvdFirewallBlockJpaRepository;
import de.bsnsoft.megarepo.database.repository.NvdFirewallSettingsJpaRepository;
import de.bsnsoft.megarepo.database.repository.NvdFirewallWhitelistJpaRepository;
import de.bsnsoft.megarepo.repository.nvd.NvdSyncService;
import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The API key for the NVD is a secret: it can be set and removed, and never read. */
class NvdFirewallControllerTest {

    private final NvdFirewallSettingsEntity settings = new NvdFirewallSettingsEntity();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        var repository = mock(NvdFirewallSettingsJpaRepository.class);
        when(repository.findById(1)).thenReturn(Optional.of(settings));
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        mockMvc = Jackson2MockMvc.standaloneSetup(new NvdFirewallController(
                repository, mock(NvdSyncService.class), mock(NvdFirewallBlockJpaRepository.class),
                mock(NvdFirewallWhitelistJpaRepository.class))).build();
    }

    private ResultActions update(String body) throws Exception {
        return mockMvc.perform(put("/api/v1/security/nvd-firewall").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("the-key"))));
    }

    @Test
    @DisplayName("responses only say whether there is a key")
    void read() throws Exception {
        mockMvc.perform(get("/api/v1/security/nvd-firewall")).andExpect(jsonPath("$.apiKeySet").value(false));

        settings.setApiKey("the-key");
        mockMvc.perform(get("/api/v1/security/nvd-firewall"))
                .andExpect(jsonPath("$.apiKeySet").value(true))
                .andExpect(content().string(not(containsString("the-key"))));
    }

    @Test
    @DisplayName("a key is set, kept by updates without one, and removed on request")
    void write() throws Exception {
        update("{\"enabled\": true, \"cvssThreshold\": 7, \"apiKey\": \" the-key \"}")
                .andExpect(jsonPath("$.apiKeySet").value(true));
        assertThat(settings.getApiKey()).isEqualTo("the-key");

        update("{\"enabled\": true, \"cvssThreshold\": 8, \"apiKey\": null}");
        update("{\"enabled\": true, \"cvssThreshold\": 8, \"apiKey\": \"\"}");
        assertThat(settings.getApiKey()).isEqualTo("the-key");
        assertThat(settings.getCvssThreshold()).isEqualTo(8);

        update("{\"enabled\": true, \"cvssThreshold\": 8, \"removeApiKey\": true}")
                .andExpect(jsonPath("$.apiKeySet").value(false));
        assertThat(settings.getApiKey()).isNull();
    }
}
