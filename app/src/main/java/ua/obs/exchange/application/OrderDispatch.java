package ua.obs.exchange.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.exchange.domain.*;

/** Sends queued orders to the bank: a short transaction before and after the call, none during it. */
@Service
public class OrderDispatch {
    private static final Logger LOG = LoggerFactory.getLogger(OrderDispatch.class);
    private static final String JOB = "exchange-dispatcher";
    private record Claimed(DispatchQueue.Lease lease, ExchangeOrder order, SigningEvidence evidence) { }
    private final OrderStore orders;
    private final OrderJournal journal;
    private final DispatchQueue queue;
    private final BankGateway bank;
    private final ExchangeProperties settings;
    private final TransactionOperations tx;
    private final Clock clock;

    public OrderDispatch(OrderStore orders, OrderJournal journal, DispatchQueue queue, BankGateway bank, ExchangeProperties settings, TransactionOperations tx, Clock clock) {
        this.orders = orders; this.journal = journal; this.queue = queue; this.bank = bank; this.settings = settings; this.tx = tx; this.clock = clock;
    }

    /** False when nothing was due. */
    public boolean dispatchNext() {
        if (!bank.configured()) return false;
        var claimed = tx.execute(status -> claim());
        if (claimed == null) return false;
        BankReply reply;
        try { reply = bank.submit(claimed.order(), claimed.evidence()); }
        catch (RuntimeException failure) {
            LOG.warn("Bank call failed for exchange order {}: {}", claimed.order().id(), failure.getClass().getName());
            reply = BankReply.unknown("BANK_UNAVAILABLE");
        }
        var answer = reply;
        tx.executeWithoutResult(status -> complete(claimed, answer));
        return true;
    }

    private Claimed claim() {
        var now = now();
        var lease = queue.claim(now, now.plus(settings.dispatchLease())).orElse(null);
        if (lease == null) return null;
        var order = orders.lock(lease.orderId()).orElseThrow();
        if (lease.attempt() > settings.dispatchAttempts()) {
            // Every earlier attempt ended with a crash or a lost lease.
            journal.bySystem(JOB, OrderAction.DISPATCH_FAILED, order, order.sending(now).fail(ExchangeOrder.ATTEMPTS_EXHAUSTED, now), ExchangeOrder.ATTEMPTS_EXHAUSTED);
            queue.done(lease);
            return null;
        }
        var sending = journal.bySystem(JOB, OrderAction.DISPATCH_STARTED, order, order.sending(now), null);
        return new Claimed(lease, sending, orders.evidence(order.id()));
    }

    private void complete(Claimed claimed, BankReply reply) {
        var now = now();
        if (!queue.holds(claimed.lease(), now)) return;
        var order = orders.lock(claimed.order().id()).orElseThrow();
        if (order.state() != OrderState.SENDING) return;
        switch (reply.outcome()) {
            case ACCEPTED -> {
                journal.bySystem(JOB, OrderAction.ACCEPTED_BY_BANK, order, order.accepted(reply.bankOrderId(), now), null);
                queue.done(claimed.lease());
            }
            case REFUSED -> {
                journal.bySystem(JOB, OrderAction.DISPATCH_FAILED, order, order.fail(reply.code(), now), reply.code());
                queue.done(claimed.lease());
            }
            case UNKNOWN -> {
                if (claimed.lease().attempt() >= settings.dispatchAttempts()) {
                    journal.bySystem(JOB, OrderAction.DISPATCH_FAILED, order, order.fail(ExchangeOrder.ATTEMPTS_EXHAUSTED, now), reply.code());
                    queue.done(claimed.lease());
                } else {
                    journal.bySystem(JOB, OrderAction.DISPATCH_POSTPONED, order, order.requeue(now), reply.code());
                    queue.retryAt(claimed.lease(), now.plus(delay(claimed.lease().attempt())));
                }
            }
        }
    }
    private Duration delay(int attempt) {
        var delay = settings.dispatchRetry().multipliedBy(1L << Math.min(12, attempt - 1));
        return delay.compareTo(Duration.ofHours(1)) > 0 ? Duration.ofHours(1) : delay;
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
