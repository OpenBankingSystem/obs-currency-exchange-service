package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;

/** ISO 4217 money currencies and their minor units; metals and test codes have none. */
public final class Currencies {
    public static final String UAH = "UAH";
    private Currencies() { }

    public static boolean known(String code) {
        if (code == null || !code.matches("[A-Z]{3}")) return false;
        try { return Currency.getInstance(code).getDefaultFractionDigits() >= 0; }
        catch (IllegalArgumentException unknown) { return false; }
    }
    public static BigDecimal major(String code, long minor) {
        return BigDecimal.valueOf(minor, Currency.getInstance(code).getDefaultFractionDigits());
    }
    public static long minor(String code, BigDecimal major, RoundingMode rounding) {
        try { return major.movePointRight(Currency.getInstance(code).getDefaultFractionDigits()).setScale(0, rounding).longValueExact(); }
        catch (ArithmeticException overflow) { throw ExchangeProblem.invalid("AMOUNT_TOO_LARGE"); }
    }
}
