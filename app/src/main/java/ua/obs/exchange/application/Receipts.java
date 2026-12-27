package ua.obs.exchange.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Remembers handled requests forever; must be called inside a transaction. */
public interface Receipts {
    record Receipt(String fingerprint, UUID orderId) { }
    void lock(UUID clientId, String principal, String key);
    Optional<Receipt> find(UUID clientId, String principal, String key);
    void save(UUID clientId, String principal, String key, Receipt receipt, Instant now);
}
