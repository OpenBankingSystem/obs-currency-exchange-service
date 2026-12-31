package ua.obs.exchange.application;

import java.time.Instant;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.SigningEvidence;
import ua.obs.exchange.domain.SigningRequest;

/** eSign service. Implementations check that every answer belongs to exactly this order and these bytes. */
public interface SigningGateway {
    SigningRequest register(ExchangeOrder order, int attempt, Instant expiresAt);
    /** Throws CONFLICT until the signature matrix is complete. */
    SigningEvidence evidence(ExchangeOrder order);
}
