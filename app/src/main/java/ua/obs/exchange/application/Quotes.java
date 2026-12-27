package ua.obs.exchange.application;

import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import ua.obs.exchange.domain.*;

/** Public reference figures for an authenticated user: official rates, grounds and an estimate without an order. */
@Service
public class Quotes {
    public record Ground(String code, String name, DealType dealType, boolean contractRequired) { }
    private final ReferenceData reference;
    public Quotes(ReferenceData reference) { this.reference = reference; }

    public OfficialRates rates(Set<String> currencies) {
        if (currencies.size() > 50 || !currencies.stream().allMatch(Currencies::known)) throw ExchangeProblem.invalid("UNKNOWN_CURRENCY");
        return reference.rates(currencies);
    }
    public Indication quote(String debitCurrency, String creditCurrency, AmountSide side, long amountMinor) {
        if (!Currencies.known(debitCurrency) || !Currencies.known(creditCurrency)) throw ExchangeProblem.invalid("UNKNOWN_CURRENCY");
        if (debitCurrency.equals(creditCurrency)) throw ExchangeProblem.invalid("SAME_CURRENCY");
        if (side == null || amountMinor < 1) throw ExchangeProblem.invalid("INVALID_AMOUNT");
        return Indication.of(debitCurrency, creditCurrency, side, amountMinor, null, reference.rates(Set.of(debitCurrency, creditCurrency)));
    }
    /** Grounds a company may choose for the deal. */
    public List<Ground> grounds(DealType deal) {
        return reference.entries(GroundCodes.DIRECTORY).stream().filter(entry -> GroundCodes.usable(entry.code(), deal))
                .map(entry -> new Ground(entry.code(), entry.name(), deal, deal != DealType.SELL && GroundCodes.requiresContract(entry.code()))).toList();
    }
}
