package ua.obs.exchange.domain;

import java.util.UUID;

/** Authenticated company user. The token is transient and must never be stored or logged. */
public record Actor(UUID userId, UUID profileId, UUID clientId, UUID sessionId, String token) {
    @Override public String toString() { return "Actor[user=" + userId + ", client=" + clientId + "]"; }
}
