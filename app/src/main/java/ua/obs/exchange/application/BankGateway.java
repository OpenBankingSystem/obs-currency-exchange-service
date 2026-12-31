package ua.obs.exchange.application;

import ua.obs.exchange.domain.BankReply;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.SigningEvidence;

public interface BankGateway {
    /** Without a connector orders stay queued instead of using up their attempts. */
    boolean configured();
    BankReply submit(ExchangeOrder order, SigningEvidence evidence);
    /** What became of an earlier submission. Never sends anything. */
    BankReply lookup(ExchangeOrder order);
}
