package de.bsnsoft.megarepo.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Which addresses MegaRepo connects to and which reverse proxies it believes. A single row;
 * the lists in it are comma separated. See {@code V28__company_network.sql} for what they mean.
 */
@Entity
@Table(name = "network_settings")
public class NetworkSettingsEntity {

    @Id
    @Column(name = "id")
    private Integer id = 1;

    @Column(name = "allowed_private_networks", nullable = false, columnDefinition = "TEXT")
    private String allowedPrivateNetworks = "";

    @Column(name = "approved_http_proxies", nullable = false, columnDefinition = "TEXT")
    private String approvedHttpProxies = "";

    @Column(name = "trusted_proxies", nullable = false, columnDefinition = "TEXT")
    private String trustedProxies = "";

    @Column(name = "upstreams_to_check", nullable = false, columnDefinition = "TEXT")
    private String upstreamsToCheck = "";

    @Column(name = "take_upstreams_until")
    private Instant takeUpstreamsUntil;

    @Column(name = "take_proxies_until")
    private Instant takeProxiesUntil;

    public Integer getId() {
        return id;
    }

    public String getAllowedPrivateNetworks() {
        return allowedPrivateNetworks;
    }

    public void setAllowedPrivateNetworks(String allowedPrivateNetworks) {
        this.allowedPrivateNetworks = allowedPrivateNetworks;
    }

    public String getApprovedHttpProxies() {
        return approvedHttpProxies;
    }

    public void setApprovedHttpProxies(String approvedHttpProxies) {
        this.approvedHttpProxies = approvedHttpProxies;
    }

    public String getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(String trustedProxies) {
        this.trustedProxies = trustedProxies;
    }

    public String getUpstreamsToCheck() {
        return upstreamsToCheck;
    }

    public void setUpstreamsToCheck(String upstreamsToCheck) {
        this.upstreamsToCheck = upstreamsToCheck;
    }

    public Instant getTakeUpstreamsUntil() {
        return takeUpstreamsUntil;
    }

    public void setTakeUpstreamsUntil(Instant takeUpstreamsUntil) {
        this.takeUpstreamsUntil = takeUpstreamsUntil;
    }

    public Instant getTakeProxiesUntil() {
        return takeProxiesUntil;
    }

    public void setTakeProxiesUntil(Instant takeProxiesUntil) {
        this.takeProxiesUntil = takeProxiesUntil;
    }
}
