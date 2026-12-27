package ua.obs.exchange.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Orders waiting for the bank. A lease lets another replica take over after a crash. */
public interface DispatchQueue {
    record Lease(UUID orderId, UUID token, int attempt) { }
    void enqueue(UUID orderId, Instant now);
    Optional<Lease> claim(Instant now, Instant leaseUntil);
    /** False when the lease expired or was taken over; the caller must then change nothing. */
    boolean holds(Lease lease, Instant now);
    void retryAt(Lease lease, Instant when);
    void done(Lease lease);
}
