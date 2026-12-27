package ua.obs.exchange.domain;

/** Direction seen from the company; it follows from which side is hryvnia. */
public enum DealType {
    BUY, SELL, CONVERT;

    public static DealType of(String debitCurrency, String creditCurrency) {
        if (Currencies.UAH.equals(debitCurrency)) return BUY;
        return Currencies.UAH.equals(creditCurrency) ? SELL : CONVERT;
    }
}
