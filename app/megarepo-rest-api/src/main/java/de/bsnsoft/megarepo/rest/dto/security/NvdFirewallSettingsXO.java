package de.bsnsoft.megarepo.rest.dto.security;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;

/**
 * Settings of the NVD firewall.
 *
 * <p>The key is write-only, like the other secrets: responses only say whether there is one. In
 * an update, a missing or blank {@code apiKey} keeps the stored one, and {@code removeApiKey}
 * deletes it.
 */
public record NvdFirewallSettingsXO(
        boolean enabled,
        @Size(max = 200) String apiKey,
        boolean apiKeySet,
        boolean removeApiKey,
        @DecimalMin("0.0") @DecimalMax("10.0") double cvssThreshold) {}
