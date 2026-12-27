package ua.obs.exchange.application;

import java.util.List;
import java.util.UUID;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.SettlementAccount;

/** Account service, always with the acting user's own access. */
public interface CompanyAccounts {
    /** Throws FORBIDDEN for an account of another company or one hidden from the user. */
    SettlementAccount read(Actor actor, UUID accountId);
    /** Every account the user can see. */
    List<SettlementAccount> visible(Actor actor);
    /** User and account limits for debiting this amount. */
    boolean debitAllowed(Actor actor, UUID accountId, long amountMinor, String currency);
}
