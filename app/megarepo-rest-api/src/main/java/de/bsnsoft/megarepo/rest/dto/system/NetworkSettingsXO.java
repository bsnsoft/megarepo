package de.bsnsoft.megarepo.rest.dto.system;

import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Which private networks MegaRepo may fetch from, and which reverse proxies it believes. In an
 * update, a list that is {@code null} stays as it is; the last three are read-only.
 *
 * @param allowedPrivateNetworks    networks such as {@code 10.1.0.0/16}, or single addresses
 * @param approvedHttpProxies       forward proxies of single repositories that may be anywhere,
 *                                  also on this machine, as {@code host:port}
 * @param trustedProxies            reverse proxies whose {@code X-Forwarded-*} headers count
 * @param configuredPrivateNetworks allowed by {@code megarepo.network.allowed-private-networks}
 * @param configuredTrustedProxies  trusted by {@code megarepo.network.trusted-proxies}, or by default
 * @param ignoredProxies            addresses that sent such headers and were not believed
 */
public record NetworkSettingsXO(
        @Size(max = 200) List<@Size(max = 100) String> allowedPrivateNetworks,
        @Size(max = 200) List<@Size(max = 300) String> approvedHttpProxies,
        @Size(max = 200) List<@Size(max = 100) String> trustedProxies,
        List<String> configuredPrivateNetworks,
        List<String> configuredTrustedProxies,
        List<String> ignoredProxies) {}
