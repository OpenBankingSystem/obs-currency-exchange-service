package ua.obs.exchange.domain;

/** ERROR blocks the order; WARNING tells what the bank may question or what could not be verified. */
public record Issue(String field, String code, Severity severity) {
    public enum Severity { ERROR, WARNING }
    public static Issue error(String field, String code) { return new Issue(field, code, Severity.ERROR); }
    public static Issue warning(String field, String code) { return new Issue(field, code, Severity.WARNING); }
    public boolean blocking() { return severity == Severity.ERROR; }
}
