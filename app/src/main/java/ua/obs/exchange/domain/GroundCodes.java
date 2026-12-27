package ua.obs.exchange.domain;

import java.util.Set;

/** National Bank directory kod_f092: 0xx and 1xx describe purchases, 2xx describe sales. */
public final class GroundCodes {
    public static final String DIRECTORY = "kod_f092";
    /** Trade, loans to residents and non-residents, lease: obligations that exist only under a contract. */
    private static final Set<String> CONTRACT = Set.of("010", "020", "030", "035");
    /** Individuals, the bank's own position and correspondent accounts; a company cannot order these. */
    private static final Set<String> NOT_FOR_COMPANIES = Set.of("070", "084", "085", "130", "218", "240", "241");
    private GroundCodes() { }

    public static boolean usable(String code, DealType deal) {
        if (code == null || !code.matches("[0-9]{3}") || NOT_FOR_COMPANIES.contains(code)) return false;
        return code.startsWith("2") == (deal == DealType.SELL);
    }
    public static boolean requiresContract(String code) { return code != null && CONTRACT.contains(code); }
}
