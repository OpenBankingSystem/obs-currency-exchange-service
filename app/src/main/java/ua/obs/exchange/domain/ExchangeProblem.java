package ua.obs.exchange.domain;

import java.util.List;

/** Stable failure code without request content. */
public final class ExchangeProblem extends RuntimeException {
    public enum Kind { INVALID, UNPROCESSABLE, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT, UNAVAILABLE }
    private final Kind kind;
    private final List<Issue> issues;
    public ExchangeProblem(Kind kind, String code) { this(kind, code, List.of()); }
    private ExchangeProblem(Kind kind, String code, List<Issue> issues) {
        super(code, null, false, false);
        this.kind = kind; this.issues = List.copyOf(issues);
    }
    public Kind kind() { return kind; }
    public String code() { return getMessage(); }
    public List<Issue> issues() { return issues; }

    public static ExchangeProblem invalid(String code) { return new ExchangeProblem(Kind.INVALID, code); }
    public static ExchangeProblem conflict(String code) { return new ExchangeProblem(Kind.CONFLICT, code); }
    public static ExchangeProblem forbidden(String code) { return new ExchangeProblem(Kind.FORBIDDEN, code); }
    public static ExchangeProblem unavailable(String code) { return new ExchangeProblem(Kind.UNAVAILABLE, code); }
    public static ExchangeProblem rejected(List<Issue> issues) { return new ExchangeProblem(Kind.UNPROCESSABLE, "ORDER_VALIDATION_FAILED", issues); }
}
