package ua.obs.exchange.application;

import java.util.UUID;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.ExchangeOrder;

/** Port to the central audit. */
public interface ExchangeAudit {
    /** Joins the caller's transaction. A null code means success. */
    void byUser(Actor actor, OrderAction action, ExchangeOrder order);
    void byBank(String workload, OrderAction action, ExchangeOrder order, String code);
    void bySystem(String job, OrderAction action, ExchangeOrder order, String code);
    /** A refused attempt, kept in its own transaction. */
    void refused(Actor actor, OrderAction action, UUID orderId, boolean denied, String code);
}
