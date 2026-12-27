package ua.obs.exchange.domain;

import java.time.Instant;

/** Actor is a user UUID, a SPIFFE URI or a job name. */
public record HistoryEntry(long revision, OrderState from, OrderState to, String operation, String actor, String code, Instant at) { }
