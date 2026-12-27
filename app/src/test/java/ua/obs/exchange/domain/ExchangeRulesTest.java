package ua.obs.exchange.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExchangeRulesTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    private static final OfficialRates RATES = new OfficialRates(TODAY, Map.of("USD", new BigDecimal("41.2500"), "EUR", new BigDecimal("48.1234"), "JPY", new BigDecimal("0.27")));

    @Test void estimatesBothSidesInMinorUnitsOfEachCurrency() {
        var buy = Indication.of("UAH", "USD", AmountSide.DEBIT, 4_125_000, null, RATES);
        assertThat(buy.creditMinor()).isEqualTo(100_000);
        assertThat(buy.rate()).isEqualByComparingTo("41.25");
        var exact = Indication.of("UAH", "EUR", AmountSide.CREDIT, 1, null, RATES);
        assertThat(exact.debitMinor()).as("rounded up so that the account covers it").isEqualTo(49);
        assertThat(Indication.of("USD", "UAH", AmountSide.DEBIT, 100_000, null, RATES).creditMinor()).isEqualTo(4_125_000);
        var convert = Indication.of("EUR", "USD", AmountSide.DEBIT, 100_000, null, RATES);
        assertThat(convert.creditMinor()).isEqualTo(116_663);
        assertThat(Indication.of("UAH", "JPY", AmountSide.DEBIT, 27_00, null, RATES).creditMinor()).as("yen has no minor units").isEqualTo(100);
        var agreed = Indication.of("UAH", "USD", AmountSide.CREDIT, 100_000, new BigDecimal("45"), RATES);
        assertThat(agreed.debitMinor()).isEqualTo(4_500_000);
        assertThat(agreed.deviation()).isEqualByComparingTo("0.090909");
    }
    @Test void refusesAmountsThatCannotBeExchanged() {
        assertThatThrownBy(() -> Indication.of("UAH", "USD", AmountSide.DEBIT, 1, null, RATES)).hasMessage("AMOUNT_TOO_SMALL");
        assertThatThrownBy(() -> Indication.of("UAH", "GBP", AmountSide.DEBIT, 100, null, RATES)).hasMessage("NO_OFFICIAL_RATE");
        assertThatThrownBy(() -> Indication.of("USD", "JPY", AmountSide.DEBIT, Long.MAX_VALUE, new BigDecimal("9999999999"), RATES)).hasMessage("AMOUNT_TOO_LARGE");
    }

    @Test void valueDatesSkipWeekendsAndDeclaredDays() {
        var calendar = new ValueDates(Set.of(LocalDate.of(2026, 12, 25)));
        var cutOff = LocalTime.of(16, 0);
        assertThat(calendar.tradeDate(TODAY, LocalTime.of(15, 59), cutOff)).isEqualTo(TODAY);
        assertThat(calendar.tradeDate(TODAY, cutOff, cutOff)).isEqualTo(TODAY.plusDays(1));
        assertThat(calendar.expected(Settlement.TOD, null, TODAY)).isEqualTo(TODAY);
        assertThat(calendar.expected(Settlement.TOM, null, TODAY)).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(calendar.expected(Settlement.SPOT, null, TODAY)).isEqualTo(LocalDate.of(2026, 12, 28));
        assertThat(calendar.expected(Settlement.FORWARD, LocalDate.of(2027, 1, 15), TODAY)).isEqualTo(LocalDate.of(2027, 1, 15));
        for (var wrong : List.of(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 16), LocalDate.of(2028, 1, 14)))
            assertThatThrownBy(() -> calendar.expected(Settlement.FORWARD, wrong, TODAY)).isInstanceOf(ExchangeProblem.class);
    }

    @Test void purchaseNeedsItsGroundContractAndDocuments() {
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", "010", contract(), documents()))).isEmpty();
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", null, null, List.of()))).containsExactly("groundCode:REQUIRED");
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", "010", null, List.of()))).containsExactly("contract:REQUIRED_FOR_GROUND", "documents:REQUIRED_FOR_GROUND");
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", "050", null, List.of()))).as("dividends have no contract").isEmpty();
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", "211", null, List.of()))).containsExactly("groundCode:GROUND_NOT_APPLICABLE");
        assertThat(codes(terms(DealType.BUY, "UAH", "USD", "084", null, List.of()))).as("individuals only").containsExactly("groundCode:GROUND_NOT_APPLICABLE");
        assertThat(codes(terms(DealType.SELL, "USD", "UAH", null, null, List.of()))).isEmpty();
        assertThat(codes(terms(DealType.SELL, "USD", "UAH", "211", null, documents()))).containsExactly("documents:NOT_ALLOWED");
        assertThat(codes(terms(DealType.CONVERT, "UAH", "USD", "050", null, List.of()))).containsExactly("dealType:DEAL_TYPE_DOES_NOT_MATCH_CURRENCIES");
        assertThat(codes(terms(DealType.BUY, "UAH", "XAU", "050", null, List.of()))).as("metals are not money").containsExactly("creditCurrency:UNKNOWN_CURRENCY");
    }

    @Test void keepsTheBanksFiguresAndNamesTheDifferences() {
        var fixed = new OrderTerms(DealType.BUY, "1", TODAY, UUID.randomUUID(), "UAH", UUID.randomUUID(), "USD", AmountSide.CREDIT, 100_000, RateType.FIXED,
                new BigDecimal("41.5"), Settlement.TOD, null, "050", null, null, List.of(), "Дивіденди", null, null, null);
        assertThat(execution(fixed, "41.50", 4_150_000, 100_000).discrepancies()).isEmpty();
        assertThat(execution(fixed, "41.60", 4_160_000, 100_000).discrepancies()).containsExactly("RATE_DIFFERS_FROM_ORDER");
        assertThat(execution(fixed, "41.50", 2_075_000, 50_000).discrepancies()).containsExactly("AMOUNT_DIFFERS_FROM_ORDER");
        assertThat(execution(fixed, "41.50", 4_200_000, 100_000).discrepancies()).containsExactly("AMOUNTS_DO_NOT_MATCH_RATE");
        assertThatThrownBy(() -> execution(fixed, "0", 1, 1)).hasMessage("INVALID_EXECUTION");
    }

    private static Execution execution(OrderTerms terms, String rate, long debited, long credited) {
        return Execution.of(terms, new BigDecimal(rate), debited, credited, null, null, TODAY, Instant.EPOCH);
    }
    private static List<String> codes(OrderTerms terms) { return OrderRules.check(terms, TODAY).stream().map(issue -> issue.field() + ":" + issue.code()).toList(); }
    private static Contract contract() { return new Contract("EXP-7", TODAY.minusMonths(2)); }
    private static List<SupportingDocument> documents() { return List.of(new SupportingDocument("Інвойс", "INV-1", TODAY.minusDays(3), 100_000L, "USD", "ACME")); }
    private static OrderTerms terms(DealType deal, String debit, String credit, String ground, Contract contract, List<SupportingDocument> documents) {
        return new OrderTerms(deal, "1", TODAY, UUID.randomUUID(), debit, UUID.randomUUID(), credit, AmountSide.DEBIT, 100_000, RateType.MARKET, null,
                Settlement.TOD, null, ground, null, contract, documents, "Оплата", null, null, null);
    }
}
