package ua.obs.exchange.domain;

/** Only an explicit refusal is final; anything unclear is retried with the same order ID. */
public record BankReply(Outcome outcome, String bankOrderId, String code) {
    public enum Outcome { ACCEPTED, REFUSED, UNKNOWN }
    public static BankReply accepted(String bankOrderId) { return new BankReply(Outcome.ACCEPTED, bankOrderId, null); }
    public static BankReply refused(String code) { return new BankReply(Outcome.REFUSED, null, code); }
    public static BankReply unknown(String code) { return new BankReply(Outcome.UNKNOWN, null, code); }
}
