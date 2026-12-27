package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * What the exchange would cost now. Rates are hryvnia per foreign unit for BUY and SELL and credit units per debit
 * unit for CONVERT. Without an agreed rate this is the official rate, never the bank's commercial one.
 */
public record Indication(long debitMinor, long creditMinor, BigDecimal rate, BigDecimal officialRate, LocalDate officialRateDate) {
    private static final int SCALE = 15;

    public static Indication of(String debitCurrency, String creditCurrency, AmountSide side, long amountMinor, BigDecimal fixedRate, OfficialRates rates) {
        var deal = DealType.of(debitCurrency, creditCurrency);
        var official = switch (deal) {
            case BUY -> rates.of(creditCurrency);
            case SELL -> rates.of(debitCurrency);
            case CONVERT -> rates.of(debitCurrency).divide(rates.of(creditCurrency), SCALE, RoundingMode.HALF_EVEN);
        };
        var rate = fixedRate == null ? official : fixedRate;
        long debit = side == AmountSide.DEBIT ? amountMinor : debitFor(deal, debitCurrency, creditCurrency, amountMinor, rate);
        long credit = side == AmountSide.CREDIT ? amountMinor : creditFor(deal, debitCurrency, creditCurrency, amountMinor, rate);
        if (debit < 1 || credit < 1) throw ExchangeProblem.invalid("AMOUNT_TOO_SMALL");
        return new Indication(debit, credit, plain(rate), plain(official), rates.date());
    }

    static long creditFor(DealType deal, String debitCurrency, String creditCurrency, long debitMinor, BigDecimal rate) {
        var debit = Currencies.major(debitCurrency, debitMinor);
        return Currencies.minor(creditCurrency, deal == DealType.BUY ? debit.divide(rate, SCALE, RoundingMode.HALF_UP) : debit.multiply(rate), RoundingMode.HALF_UP);
    }
    /** Rounded up: the account must hold enough for the whole ordered amount. */
    private static long debitFor(DealType deal, String debitCurrency, String creditCurrency, long creditMinor, BigDecimal rate) {
        var credit = Currencies.major(creditCurrency, creditMinor);
        return Currencies.minor(debitCurrency, deal == DealType.BUY ? credit.multiply(rate) : credit.divide(rate, SCALE, RoundingMode.UP), RoundingMode.UP);
    }

    /** Share by which the agreed rate differs from the official one. */
    public BigDecimal deviation() {
        return rate.subtract(officialRate).abs().divide(officialRate, 6, RoundingMode.HALF_UP);
    }
    private static BigDecimal plain(BigDecimal value) {
        var stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
