package ua.obs.exchange.application;

import java.math.BigInteger;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import ua.obs.exchange.domain.*;

/** Checks that need other services. Runs outside database transactions. */
@Component
public class OrderChecks {
    static final ZoneId KYIV = ZoneId.of("Europe/Kyiv");
    private final CompanyAccounts accounts;
    private final ReferenceData reference;
    private final ExchangeProperties settings;
    private final Clock clock;

    public OrderChecks(CompanyAccounts accounts, ReferenceData reference, ExchangeProperties settings, Clock clock) {
        this.accounts = accounts; this.reference = reference; this.settings = settings; this.clock = clock;
    }

    LocalDate today() { return LocalDate.now(clock.withZone(KYIV)); }

    void structural(OrderTerms terms) {
        var issues = OrderRules.check(terms, today());
        if (!issues.isEmpty()) throw ExchangeProblem.rejected(issues);
    }

    Assessment assess(Actor actor, OrderTerms terms) {
        structural(terms);
        var issues = new ArrayList<Issue>();
        var debit = accounts.read(actor, terms.debitAccountId());
        var credit = accounts.read(actor, terms.creditAccountId());
        account(debit, terms.debitCurrency(), "debitAccountId", issues);
        account(credit, terms.creditCurrency(), "creditAccountId", issues);
        var indication = Indication.of(terms.debitCurrency(), terms.creditCurrency(), terms.amountSide(), terms.amountMinor(), terms.fixedRate(),
                reference.rates(Set.of(terms.debitCurrency(), terms.creditCurrency())));
        if (indication.deviation().compareTo(settings.rateDeviationWarning()) > 0) issues.add(Issue.warning("fixedRate", "FAR_FROM_OFFICIAL_RATE"));
        directory(GroundCodes.DIRECTORY, terms.groundCode(), "groundCode", issues);
        directory("kl_r040", terms.operationCode(), "operationCode", issues);
        if (issues.stream().noneMatch(Issue::blocking)) funds(actor, terms, debit, indication, issues);
        return new Assessment(issues, indication, valueDate(terms, issues), debit, credit);
    }

    private void account(SettlementAccount account, String currency, String field, List<Issue> issues) {
        if (!account.active()) issues.add(Issue.error(field, "ACCOUNT_NOT_ACTIVE"));
        if (!account.currency().equals(currency)) issues.add(Issue.error(field, "ACCOUNT_CURRENCY_MISMATCH"));
    }

    private void directory(String directory, String code, String field, List<Issue> issues) {
        if (code == null) return;
        switch (reference.status(directory, code)) {
            case FOUND -> { }
            case NOT_FOUND -> issues.add(Issue.error(field, "UNKNOWN_CODE"));
            case UNAVAILABLE -> issues.add(Issue.warning(field, "NOT_VERIFIED"));
        }
    }

    private void funds(Actor actor, OrderTerms terms, SettlementAccount debit, Indication indication, List<Issue> issues) {
        if (!accounts.debitAllowed(actor, debit.id(), indication.debitMinor(), terms.debitCurrency())) issues.add(Issue.error("debitAccountId", "DEBIT_NOT_ALLOWED"));
        // Funds may still arrive before settlement and the balance is a snapshot, so the bank decides.
        if (debit.ownFundsMinor() == null) issues.add(Issue.warning("debitAccountId", "BALANCE_NOT_VERIFIED"));
        else if (debit.ownFundsMinor() + debit.overdraftMinor() < indication.debitMinor()) issues.add(Issue.warning("amountMinor", "INSUFFICIENT_FUNDS"));
        if (terms.dealType() == DealType.BUY) need(actor, terms, indication, issues);
    }

    /** A company buys currency only when its own holdings in that currency do not cover the need. */
    private void need(Actor actor, OrderTerms terms, Indication indication, List<Issue> issues) {
        var held = BigInteger.ZERO;
        boolean complete = true;
        for (var account : accounts.visible(actor)) {
            if (!account.active() || !account.currency().equals(terms.creditCurrency())) continue;
            if (account.ownFundsMinor() == null) complete = false;
            else if (account.ownFundsMinor() > 0) held = held.add(BigInteger.valueOf(account.ownFundsMinor()));
        }
        if (held.compareTo(BigInteger.valueOf(indication.creditMinor())) >= 0) issues.add(terms.ownFundsExemption() == null
                ? Issue.error("ownFundsExemption", "OWN_CURRENCY_IS_SUFFICIENT") : Issue.warning("ownFundsExemption", "OWN_CURRENCY_IS_SUFFICIENT"));
        else if (!complete) issues.add(Issue.warning("creditAccountId", "OWN_CURRENCY_NOT_VERIFIED"));
    }

    private LocalDate valueDate(OrderTerms terms, List<Issue> issues) {
        var now = ZonedDateTime.now(clock.withZone(KYIV));
        var today = now.toLocalDate();
        var days = new LinkedHashSet<LocalDate>();
        for (int i = 0; i <= ValueDates.HORIZON_DAYS; i++) days.add(today.plusDays(i));
        if (terms.settlementDate() != null) days.add(terms.settlementDate());
        var declared = reference.nonWorking(days);
        if (declared.isEmpty()) issues.add(Issue.warning("settlement", "BANK_CALENDAR_NOT_VERIFIED"));
        var calendar = new ValueDates(declared.orElse(Set.of()));
        try { return calendar.expected(terms.settlement(), terms.settlementDate(), calendar.tradeDate(today, now.toLocalTime(), settings.cutOff())); }
        catch (ExchangeProblem problem) {
            if (problem.issues().isEmpty()) throw problem;
            issues.addAll(problem.issues());
            return null;
        }
    }
}
