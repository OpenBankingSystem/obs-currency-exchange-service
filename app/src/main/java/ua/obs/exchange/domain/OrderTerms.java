package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Everything the company decides about the exchange. Signed as a whole. */
public record OrderTerms(DealType dealType, String documentNumber, LocalDate documentDate, UUID debitAccountId, String debitCurrency,
        UUID creditAccountId, String creditCurrency, AmountSide amountSide, long amountMinor, RateType rateType, BigDecimal fixedRate,
        Settlement settlement, LocalDate settlementDate, String groundCode, String operationCode, Contract contract,
        List<SupportingDocument> documents, String purpose, String ownFundsExemption, String contactName, String contactPhone) {
    public OrderTerms { documents = documents == null ? List.of() : List.copyOf(documents); }

    public boolean acquiresCurrency() { return dealType != DealType.SELL; }
}
