package ua.obs.exchange.application;

import java.time.Instant;
import java.util.UUID;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.SigningEvidence;
import ua.obs.exchange.domain.SigningRequest;

/** eSign service. Implementations check that every answer belongs to exactly this order and these bytes. */
public interface SigningGateway {
    SigningRequest register(ExchangeOrder order, UUID signer, int attempt, Instant expiresAt);
    /** Throws CONFLICT until the signer has signed. */
    SigningEvidence evidence(ExchangeOrder order);
}
