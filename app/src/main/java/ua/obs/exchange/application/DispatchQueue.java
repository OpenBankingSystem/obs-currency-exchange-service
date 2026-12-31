package ua.obs.exchange.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Orders waiting for the bank. A lease lets another replica take over after a crash. */
public interface DispatchQueue {
    /** submitted: an earlier attempt may have reached the bank, so the bank must be asked before another one. */
    record Lease(UUID orderId, UUID token, int attempt, boolean submitted) { }
    void enqueue(UUID orderId, Instant now);
    Optional<Lease> claim(Instant now, Instant leaseUntil);
    /** False when the lease expired or was taken over; the caller must then change nothing. */
    boolean holds(Lease lease, Instant now);
    /** Marks the attempt before the bank is called and renews the lease. False when the lease is lost; nothing may be sent then. */
    boolean startSubmission(Lease lease, Instant now, Instant leaseUntil);
    /** Locks the order's place in the queue and tells whether the bank may have it. Call before locking the order, as the dispatcher does. */
    boolean lockSubmitted(UUID orderId);
    /** Ends the queueing whoever holds the lease. */
    void finish(UUID orderId);
    void retryAt(Lease lease, Instant when);
    void done(Lease lease);
}
