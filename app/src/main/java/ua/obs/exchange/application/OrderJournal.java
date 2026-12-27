package ua.obs.exchange.application;

import org.springframework.stereotype.Component;
import ua.obs.exchange.domain.Actor;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.HistoryEntry;
import ua.obs.exchange.domain.OrderState;

/** Stores the next revision together with its history line and audit event, in the caller's transaction. */
@Component
class OrderJournal {
    private final OrderStore orders;
    private final ExchangeAudit audit;
    OrderJournal(OrderStore orders, ExchangeAudit audit) { this.orders = orders; this.audit = audit; }

    ExchangeOrder created(Actor actor, ExchangeOrder draft) {
        var order = orders.insert(draft);
        history(null, order, OrderAction.CREATED, actor.userId().toString(), null);
        audit.byUser(actor, OrderAction.CREATED, order);
        return order;
    }
    ExchangeOrder byUser(Actor actor, OrderAction action, ExchangeOrder before, ExchangeOrder after) {
        orders.update(after);
        history(before.state(), after, action, actor.userId().toString(), null);
        audit.byUser(actor, action, after);
        return after;
    }
    ExchangeOrder byBank(String workload, OrderAction action, ExchangeOrder before, ExchangeOrder after, String code) {
        orders.update(after);
        history(before.state(), after, action, workload, code);
        audit.byBank(workload, action, after, code);
        return after;
    }
    ExchangeOrder bySystem(String job, OrderAction action, ExchangeOrder before, ExchangeOrder after, String code) {
        orders.update(after);
        history(before.state(), after, action, job, code);
        audit.bySystem(job, action, after, code);
        return after;
    }
    private void history(OrderState from, ExchangeOrder order, OrderAction action, String actor, String code) {
        orders.record(order.id(), new HistoryEntry(order.revision(), from, order.state(), action.name(), actor, code, order.updatedAt()));
    }
}
