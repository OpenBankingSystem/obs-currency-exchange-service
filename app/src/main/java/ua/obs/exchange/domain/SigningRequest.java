package ua.obs.exchange.domain;

import java.time.Instant;
import java.util.UUID;

/** Request opened in the eSign service for one signer. The attempt grows when an expired request is replaced. */
public record SigningRequest(UUID requestId, UUID signer, Instant expiresAt, String signingHash, int attempt, boolean testSigning) {
    public boolean active(Instant now) { return now.isBefore(expiresAt); }
}
