package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** The bank's actual figures. The bank is the source of truth, so differences from the order are recorded, not refused. */
public record Execution(BigDecimal rate, long debitedMinor, long creditedMinor, Long commissionMinor, String commissionCurrency,
        LocalDate valueDate, Instant executedAt, List<String> discrepancies) {
    public Execution { discrepancies = List.copyOf(discrepancies); }

    public static Execution of(OrderTerms terms, BigDecimal rate, long debitedMinor, long creditedMinor, Long commissionMinor,
            String commissionCurrency, LocalDate valueDate, Instant executedAt) {
        if (!OrderRules.validRate(rate) || debitedMinor < 1 || creditedMinor < 1 || valueDate == null || executedAt == null
                || (commissionMinor == null) != (commissionCurrency == null)
                || commissionMinor != null && (commissionMinor < 0 || !Currencies.known(commissionCurrency))) throw ExchangeProblem.invalid("INVALID_EXECUTION");
        var found = new ArrayList<String>();
        if (terms.rateType() == RateType.FIXED && terms.fixedRate().compareTo(rate) != 0) found.add("RATE_DIFFERS_FROM_ORDER");
        if ((terms.amountSide() == AmountSide.DEBIT ? debitedMinor : creditedMinor) != terms.amountMinor()) found.add("AMOUNT_DIFFERS_FROM_ORDER");
        if (!consistent(terms, rate, debitedMinor, creditedMinor)) found.add("AMOUNTS_DO_NOT_MATCH_RATE");
        return new Execution(rate, debitedMinor, creditedMinor, commissionMinor, commissionCurrency, valueDate, executedAt, found);
    }

    /** Either side may be the rounded one, so a one-unit change of the debit covers its own rounding. */
    private static boolean consistent(OrderTerms terms, BigDecimal rate, long debited, long credited) {
        long low = Indication.creditFor(terms.dealType(), terms.debitCurrency(), terms.creditCurrency(), debited - 1, rate);
        long high = Indication.creditFor(terms.dealType(), terms.debitCurrency(), terms.creditCurrency(), debited + 1, rate);
        return credited >= low - 1 && credited <= high + 1;
    }
}
