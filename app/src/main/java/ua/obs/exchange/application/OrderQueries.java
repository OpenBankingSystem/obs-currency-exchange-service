package ua.obs.exchange.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.exchange.domain.*;

@Service
public class OrderQueries {
    public record Page(List<ExchangeOrder> orders, UUID next) { }
    private final OrderStore orders;
    private final CustomerAccess access;
    private final OrderChecks checks;
    private final TransactionOperations tx;

    public OrderQueries(OrderStore orders, CustomerAccess access, OrderChecks checks, TransactionOperations tx) {
        this.orders = orders; this.access = access; this.checks = checks; this.tx = tx;
    }

    public ExchangeOrder get(Actor actor, UUID id) {
        read(actor, id);
        return find(actor, id);
    }
    public Page list(Actor actor, OrderState state, DealType dealType, UUID before, int size) {
        read(actor, null);
        if (size < 1 || size > 100) throw ExchangeProblem.invalid("INVALID_PAGE_SIZE");
        var found = tx.execute(status -> orders.list(actor.clientId(), state, dealType, before, size + 1));
        return found.size() <= size ? new Page(found, null) : new Page(found.subList(0, size), found.get(size - 1).id());
    }
    public List<HistoryEntry> history(Actor actor, UUID id) {
        read(actor, id);
        find(actor, id);
        return tx.execute(status -> orders.history(id));
    }
    /** The same checks as before signing, without changing the order. */
    public Assessment check(Actor actor, UUID id) {
        read(actor, id);
        return checks.assess(actor, find(actor, id).terms());
    }

    private void read(Actor actor, UUID id) { access.require(actor, "PAYMENTS_READ", "READ", id); }
    private ExchangeOrder find(Actor actor, UUID id) {
        return tx.execute(status -> orders.find(actor.clientId(), id)).orElseThrow(OrderQueries::notFound);
    }
    static ExchangeProblem notFound() { return new ExchangeProblem(ExchangeProblem.Kind.NOT_FOUND, "ORDER_NOT_FOUND"); }
}
