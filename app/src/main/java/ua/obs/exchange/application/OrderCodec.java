package ua.obs.exchange.application;

import java.util.UUID;
import ua.obs.exchange.domain.OrderTerms;
import ua.obs.exchange.domain.SettlementAccount;
import ua.obs.exchange.domain.SignedTerms;

public interface OrderCodec {
    /** The exact bytes the user signs: order ID, both account numbers and all terms. */
    SignedTerms sign(UUID orderId, OrderTerms terms, SettlementAccount debit, SettlementAccount credit);
    /** SHA-256 over the command, to tell a repeated request from a reused key. */
    String fingerprint(Object... parts);
}
