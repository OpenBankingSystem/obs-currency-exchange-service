package ua.obs.exchange.application;

/** Name in history and audit, generic audit operation, and the permission a user needs. */
public enum OrderAction {
    CREATED("CREATE", "PAYMENTS_CREATE", "CREATE"),
    REPLACED("UPDATE", "PAYMENTS_CREATE", "CREATE"),
    READY("UPDATE", "PAYMENTS_CREATE", "CREATE"),
    SIGNING_REQUESTED("SIGN", "PAYMENTS_APPROVE", "APPROVE"),
    AUTHORIZED("SIGN", "PAYMENTS_APPROVE", "APPROVE"),
    SUBMITTED("SUBMIT", "PAYMENTS_SEND", "SEND"),
    RETRIED("SUBMIT", "PAYMENTS_SEND", "SEND"),
    CANCELLED("CANCEL", "PAYMENTS_CANCEL", "CANCEL"),
    DISPATCH_STARTED("SUBMIT", null, null),
    DISPATCH_POSTPONED("SUBMIT", null, null),
    /** The bank may have the order; lookups go on. */
    DISPATCH_UNKNOWN("SUBMIT", null, null),
    DISPATCH_FAILED("SUBMIT", null, null),
    ACCEPTED_BY_BANK("SUBMIT", null, null),
    EXECUTED("UPDATE", null, null),
    REJECTED("UPDATE", null, null);

    private final String operation;
    private final String feature;
    private final String permission;
    OrderAction(String operation, String feature, String permission) { this.operation = operation; this.feature = feature; this.permission = permission; }
    public String operation() { return operation; }
    String feature() { return feature; }
    String permission() { return permission; }
}
