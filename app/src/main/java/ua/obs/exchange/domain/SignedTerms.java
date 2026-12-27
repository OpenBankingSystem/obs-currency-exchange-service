package ua.obs.exchange.domain;

/** Immutable bytes fixed when the order became READY, their SHA-256 and the account numbers inside them. */
public record SignedTerms(byte[] content, String hash, String debitIban, String creditIban) { }
