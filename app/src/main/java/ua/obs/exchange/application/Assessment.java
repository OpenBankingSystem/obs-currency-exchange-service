package ua.obs.exchange.application;

import java.time.LocalDate;
import java.util.List;
import ua.obs.exchange.domain.ExchangeProblem;
import ua.obs.exchange.domain.Indication;
import ua.obs.exchange.domain.Issue;
import ua.obs.exchange.domain.SettlementAccount;

/** Result of checking an order against accounts, directories, rates and the bank calendar. */
public record Assessment(List<Issue> issues, Indication indication, LocalDate expectedValueDate, SettlementAccount debit, SettlementAccount credit) {
    public Assessment { issues = List.copyOf(issues); }
    public boolean valid() { return issues.stream().noneMatch(Issue::blocking); }
    Assessment requireValid() {
        if (!valid()) throw ExchangeProblem.rejected(issues);
        return this;
    }
}
