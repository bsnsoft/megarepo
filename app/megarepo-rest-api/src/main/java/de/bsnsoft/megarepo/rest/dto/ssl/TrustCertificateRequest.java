package de.bsnsoft.megarepo.rest.dto.ssl;

import jakarta.validation.constraints.NotNull;

public record TrustCertificateRequest(@NotNull Boolean trusted) {}
