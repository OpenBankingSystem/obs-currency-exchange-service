package ua.obs.exchange.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Rules that need nothing but the order itself and today's date. A draft that breaks them is not stored. */
public final class OrderRules {
    static final int MAX_DOCUMENTS = 5;
    static final int MAX_DOCUMENT_AGE_DAYS = 10;
    private final List<Issue> issues = new ArrayList<>();
    private OrderRules() { }

    public static List<Issue> check(OrderTerms terms, LocalDate today) {
        if (terms == null) throw ExchangeProblem.invalid("INVALID_REQUEST");
        var rules = new OrderRules();
        rules.parties(terms);
        rules.amountAndRate(terms);
        rules.settlement(terms);
        rules.ground(terms);
        rules.document(terms, today);
        return List.copyOf(rules.issues);
    }

    private void parties(OrderTerms terms) {
        required(terms.debitAccountId(), "debitAccountId");
        required(terms.creditAccountId(), "creditAccountId");
        if (terms.debitAccountId() != null && terms.debitAccountId().equals(terms.creditAccountId())) error("creditAccountId", "SAME_ACCOUNT");
        boolean debit = currency(terms.debitCurrency(), "debitCurrency");
        boolean credit = currency(terms.creditCurrency(), "creditCurrency");
        if (!required(terms.dealType(), "dealType") || !debit || !credit) return;
        if (terms.debitCurrency().equals(terms.creditCurrency())) error("creditCurrency", "SAME_CURRENCY");
        else if (terms.dealType() != DealType.of(terms.debitCurrency(), terms.creditCurrency())) error("dealType", "DEAL_TYPE_DOES_NOT_MATCH_CURRENCIES");
    }

    private void amountAndRate(OrderTerms terms) {
        required(terms.amountSide(), "amountSide");
        if (terms.amountMinor() < 1 || terms.amountMinor() > 1_000_000_000_000_000L) error("amountMinor", "INVALID_AMOUNT");
        if (!required(terms.rateType(), "rateType")) return;
        if (terms.rateType() == RateType.MARKET) { if (terms.fixedRate() != null) error("fixedRate", "NOT_ALLOWED"); }
        else if (terms.fixedRate() == null) error("fixedRate", "REQUIRED");
        else if (!validRate(terms.fixedRate())) error("fixedRate", "INVALID_RATE");
    }

    private void settlement(OrderTerms terms) {
        if (!required(terms.settlement(), "settlement")) return;
        if (terms.settlement() != Settlement.FORWARD) { if (terms.settlementDate() != null) error("settlementDate", "NOT_ALLOWED"); }
        else if (terms.settlementDate() == null) error("settlementDate", "REQUIRED");
    }

    private void ground(OrderTerms terms) {
        if (terms.dealType() == null) return;
        if (terms.groundCode() == null) { if (terms.acquiresCurrency()) error("groundCode", "REQUIRED"); }
        else if (!GroundCodes.usable(terms.groundCode(), terms.dealType())) error("groundCode", "GROUND_NOT_APPLICABLE");
        if (terms.operationCode() != null && !terms.operationCode().matches("[0-9A-Z]{4}")) error("operationCode", "INVALID_FORMAT");

        var contract = terms.contract();
        if (contract != null) {
            text(contract.number(), "contract.number", 64, true);
            required(contract.date(), "contract.date");
        }
        if (terms.acquiresCurrency() && GroundCodes.requiresContract(terms.groundCode())) {
            if (contract == null) error("contract", "REQUIRED_FOR_GROUND");
            if (terms.documents().isEmpty()) error("documents", "REQUIRED_FOR_GROUND");
        }
        if (!terms.documents().isEmpty() && !terms.acquiresCurrency()) error("documents", "NOT_ALLOWED");
        if (terms.documents().size() > MAX_DOCUMENTS) error("documents", "TOO_MANY");
        else for (int i = 0; i < terms.documents().size(); i++) supporting(terms.documents().get(i), "documents[" + i + "].");
        if (text(terms.ownFundsExemption(), "ownFundsExemption", 500, false) && terms.ownFundsExemption() != null
                && terms.dealType() != DealType.BUY) error("ownFundsExemption", "NOT_ALLOWED");
    }

    private void supporting(SupportingDocument document, String path) {
        text(document.type(), path + "type", 50, true);
        text(document.number(), path + "number", 50, true);
        required(document.date(), path + "date");
        text(document.counterparty(), path + "counterparty", 100, false);
        if ((document.amountMinor() == null) != (document.currency() == null)) error(path + "amountMinor", "AMOUNT_AND_CURRENCY_TOGETHER");
        if (document.amountMinor() != null && document.amountMinor() < 1) error(path + "amountMinor", "INVALID_AMOUNT");
        if (document.currency() != null) currency(document.currency(), path + "currency");
    }

    private void document(OrderTerms terms, LocalDate today) {
        text(terms.documentNumber(), "documentNumber", 32, true);
        if (required(terms.documentDate(), "documentDate")) {
            if (terms.documentDate().isAfter(today)) error("documentDate", "DATE_IN_FUTURE");
            else if (terms.documentDate().isBefore(today.minusDays(MAX_DOCUMENT_AGE_DAYS))) error("documentDate", "DOCUMENT_EXPIRED");
        }
        text(terms.purpose(), "purpose", 420, true);
        text(terms.contactName(), "contactName", 255, false);
        if (terms.contactPhone() != null && !terms.contactPhone().matches("\\+[0-9]{8,15}")) error("contactPhone", "INVALID_FORMAT");
    }

    /** At most 10 digits before the point and 8 after it. */
    public static boolean validRate(BigDecimal rate) {
        return rate != null && rate.signum() > 0 && rate.scale() <= 8 && rate.scale() >= -10 && rate.compareTo(BigDecimal.TEN.pow(10)) < 0;
    }

    private boolean currency(String code, String field) {
        if (!required(code, field)) return false;
        if (Currencies.known(code)) return true;
        error(field, "UNKNOWN_CURRENCY");
        return false;
    }
    private boolean text(String value, String field, int limit, boolean mandatory) {
        if (value == null) return !mandatory || required(null, field);
        if (!value.isBlank() && value.equals(value.strip()) && value.length() <= limit
                && value.codePoints().noneMatch(Character::isISOControl)) return true;
        error(field, "INVALID_TEXT");
        return false;
    }
    private boolean required(Object value, String field) {
        if (value == null) error(field, "REQUIRED");
        return value != null;
    }
    private void error(String field, String code) { issues.add(Issue.error(field, code)); }
}
