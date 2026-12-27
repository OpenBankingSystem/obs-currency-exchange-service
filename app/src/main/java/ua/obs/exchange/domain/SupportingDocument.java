package ua.obs.exchange.domain;

import java.time.LocalDate;

/** Reference to a document that proves the need for currency; the file itself is not stored here. */
public record SupportingDocument(String type, String number, LocalDate date, Long amountMinor, String currency, String counterparty) { }
