package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/** National Bank hryvnia rates for one unit and the day they were set for. */
public record OfficialRates(LocalDate date, Map<String, BigDecimal> uahPerUnit) {
    public OfficialRates { uahPerUnit = Map.copyOf(uahPerUnit); }

    BigDecimal of(String currency) {
        if (Currencies.UAH.equals(currency)) return BigDecimal.ONE;
        var rate = uahPerUnit.get(currency);
        if (rate == null) throw new ExchangeProblem(ExchangeProblem.Kind.UNPROCESSABLE, "NO_OFFICIAL_RATE");
        return rate;
    }
}
