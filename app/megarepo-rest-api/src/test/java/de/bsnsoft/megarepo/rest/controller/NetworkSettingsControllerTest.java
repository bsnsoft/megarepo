package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.repository.network.NetworkSettingsService;
import de.bsnsoft.megarepo.repository.network.NetworkSettingsService.NetworkSettings;
import de.bsnsoft.megarepo.rest.Jackson2MockMvc;
import de.bsnsoft.megarepo.rest.advice.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NetworkSettingsControllerTest {

    private static final NetworkSettings SETTINGS = new NetworkSettings(
            List.of("10.1.0.0/16"), List.of("cntlm.corp.example:3128"), List.of("10.0.0.9"),
            List.of("192.168.7.5"), List.of("127.0.0.0/8"), List.of("10.0.0.66"));

    private final NetworkSettingsService service = mock(NetworkSettingsService.class);
    private final MockMvc mockMvc = Jackson2MockMvc.standaloneSetup(new NetworkSettingsController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    @DisplayName("the settings of the UI and of the deployment are told apart")
    void read() throws Exception {
        when(service.current()).thenReturn(SETTINGS);

        mockMvc.perform(get("/api/v1/system/network"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedPrivateNetworks[0]").value("10.1.0.0/16"))
                .andExpect(jsonPath("$.approvedHttpProxies[0]").value("cntlm.corp.example:3128"))
                .andExpect(jsonPath("$.trustedProxies[0]").value("10.0.0.9"))
                .andExpect(jsonPath("$.configuredPrivateNetworks[0]").value("192.168.7.5"))
                .andExpect(jsonPath("$.configuredTrustedProxies[0]").value("127.0.0.0/8"))
                .andExpect(jsonPath("$.ignoredProxies[0]").value("10.0.0.66"));
    }

    @Test
    @DisplayName("a list that is not sent stays as it is, and a mistake is explained")
    void write() throws Exception {
        when(service.save(List.of("10.1.0.0/16"), null, null)).thenReturn(SETTINGS);
        when(service.save(List.of("127.0.0.1"), null, null)).thenThrow(new ValidationException("'127.0.0.1' cannot be allowed"));

        mockMvc.perform(put("/api/v1/system/network").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"allowedPrivateNetworks\": [\"10.1.0.0/16\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trustedProxies[0]").value("10.0.0.9"));
        mockMvc.perform(put("/api/v1/system/network").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"allowedPrivateNetworks\": [\"127.0.0.1\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("'127.0.0.1' cannot be allowed"));
    }
}
