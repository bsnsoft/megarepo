package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.repository.network.NetworkSettingsService;
import de.bsnsoft.megarepo.repository.network.NetworkSettingsService.NetworkSettings;
import de.bsnsoft.megarepo.rest.dto.system.NetworkSettingsXO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Allowed private networks and trusted reverse proxies (<em>System → HTTP</em>). Changes apply
 * without a restart.
 */
@RestController
@RequestMapping("/api/v1/system/network")
public class NetworkSettingsController {

    private final NetworkSettingsService service;

    public NetworkSettingsController(NetworkSettingsService service) {
        this.service = service;
    }

    @GetMapping
    public NetworkSettingsXO get() {
        return toXO(service.current());
    }

    @PutMapping
    public NetworkSettingsXO update(@Valid @RequestBody NetworkSettingsXO request) {
        return toXO(service.save(
                request.allowedPrivateNetworks(), request.approvedHttpProxies(), request.trustedProxies()));
    }

    private static NetworkSettingsXO toXO(NetworkSettings settings) {
        return new NetworkSettingsXO(
                settings.allowedPrivateNetworks(),
                settings.approvedHttpProxies(),
                settings.trustedProxies(),
                settings.configuredPrivateNetworks(),
                settings.configuredTrustedProxies(),
                settings.ignoredProxies());
    }
}
