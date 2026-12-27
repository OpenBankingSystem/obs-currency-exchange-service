package ua.obs.exchange.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.exchange.domain.*;

/**
 * Commands of a company user. Other services are asked before the transaction starts; the transaction then locks the
 * order and requires the same revision, so nothing that was checked can have changed.
 */
@Service
public class OrderCommands {
    private final OrderStore orders;
    private final OrderJournal journal;
    private final OrderChecks checks;
    private final OrderCodec codec;
    private final Receipts receipts;
    private final DispatchQueue dispatches;
    private final CustomerAccess access;
    private final SigningGateway signing;
    private final ExchangeAudit audit;
    private final ExchangeProperties settings;
    private final TransactionOperations tx;
    private final Clock clock;

    public OrderCommands(OrderStore orders, OrderJournal journal, OrderChecks checks, OrderCodec codec, Receipts receipts, DispatchQueue dispatches,
            CustomerAccess access, SigningGateway signing, ExchangeAudit audit, ExchangeProperties settings, TransactionOperations tx, Clock clock) {
        this.orders = orders; this.journal = journal; this.checks = checks; this.codec = codec; this.receipts = receipts; this.dispatches = dispatches;
        this.access = access; this.signing = signing; this.audit = audit; this.settings = settings; this.tx = tx; this.clock = clock;
    }

    public ExchangeOrder create(Actor actor, String key, OrderTerms terms) {
        return execute(actor, key, OrderAction.CREATED, null, null, terms, () -> { checks.structural(terms); return terms; },
                valid -> journal.created(actor, ExchangeOrder.draft(actor.clientId(), actor.userId(), valid, now())));
    }

    public ExchangeOrder replace(Actor actor, String key, UUID id, long revision, OrderTerms terms) {
        return execute(actor, key, OrderAction.REPLACED, id, revision, terms, () -> { checks.structural(terms); return terms; }, valid -> {
            var order = locked(actor, id, revision);
            return journal.byUser(actor, OrderAction.REPLACED, order, order.replace(valid, now()));
        });
    }

    /** Fixes the exact content to be signed. */
    public ExchangeOrder ready(Actor actor, String key, UUID id, long revision) {
        return execute(actor, key, OrderAction.READY, id, revision, null, () -> {
            var order = current(actor, id, revision);
            order.require(OrderState.DRAFT);
            return checks.assess(actor, order.terms()).requireValid();
        }, assessment -> {
            var order = locked(actor, id, revision);
            var content = codec.sign(id, order.terms(), assessment.debit(), assessment.credit());
            return journal.byUser(actor, OrderAction.READY, order, order.ready(content, assessment.indication(), now()));
        });
    }

    /** Opens an eSign request for the acting user, or returns the one that is still open for them. */
    public ExchangeOrder requestSigning(Actor actor, String key, UUID id, long revision) {
        return execute(actor, key, OrderAction.SIGNING_REQUESTED, id, revision, null, () -> {
            var order = current(actor, id, revision);
            order.require(OrderState.READY);
            var open = order.signing();
            if (open != null && open.active(now())) {
                if (!open.signer().equals(actor.userId())) throw ExchangeProblem.conflict("SIGNING_BY_ANOTHER_USER");
                return open;
            }
            int attempt = open == null ? 1 : open.attempt() + 1;
            var opened = signing.register(order, actor.userId(), attempt, now().plus(settings.signingTime()));
            // An answer lost earlier can leave an expired request under this attempt.
            return opened.active(now()) ? opened : signing.register(order, actor.userId(), attempt + 1, now().plus(settings.signingTime()));
        }, request -> {
            var order = locked(actor, id, revision);
            if (request.equals(order.signing())) return order;
            return journal.byUser(actor, OrderAction.SIGNING_REQUESTED, order, order.signing(request, now()));
        });
    }

    /** Accepts the finished signature and keeps its evidence. */
    public ExchangeOrder authorize(Actor actor, String key, UUID id, long revision) {
        return execute(actor, key, OrderAction.AUTHORIZED, id, revision, null, () -> {
            var order = current(actor, id, revision);
            order.require(OrderState.READY);
            if (order.signing() == null) throw ExchangeProblem.conflict("SIGNATURE_REQUIRED");
            return signing.evidence(order);
        }, evidence -> {
            var order = locked(actor, id, revision);
            var authorized = order.authorize(evidence.requestId(), now());
            orders.saveEvidence(id, evidence);
            return journal.byUser(actor, OrderAction.AUTHORIZED, order, authorized);
        });
    }

    public ExchangeOrder submit(Actor actor, String key, UUID id, long revision) { return send(actor, key, OrderAction.SUBMITTED, OrderState.AUTHORIZED, id, revision); }

    /** Repeats an order whose fate at the bank is unknown; the same order ID protects from a second exchange. */
    public ExchangeOrder retry(Actor actor, String key, UUID id, long revision) { return send(actor, key, OrderAction.RETRIED, OrderState.FAILED, id, revision); }

    public ExchangeOrder cancel(Actor actor, String key, UUID id, long revision) {
        return execute(actor, key, OrderAction.CANCELLED, id, revision, null, () -> null, nothing -> {
            var order = locked(actor, id, revision);
            return journal.byUser(actor, OrderAction.CANCELLED, order, order.cancel(now()));
        });
    }

    private ExchangeOrder send(Actor actor, String key, OrderAction action, OrderState from, UUID id, long revision) {
        return execute(actor, key, action, id, revision, null, () -> {
            var order = current(actor, id, revision);
            order.require(from);
            if (from == OrderState.FAILED && !order.retryable()) throw ExchangeProblem.conflict("ORDER_NOT_RETRYABLE");
            var assessment = checks.assess(actor, order.terms()).requireValid();
            if (!assessment.debit().iban().equals(order.signed().debitIban()) || !assessment.credit().iban().equals(order.signed().creditIban()))
                throw ExchangeProblem.conflict("ACCOUNT_NUMBER_CHANGED");
            return assessment;
        }, assessment -> {
            var order = locked(actor, id, revision);
            var queued = journal.byUser(actor, action, order, order.queue(assessment.indication(), assessment.expectedValueDate(), now()));
            dispatches.enqueue(id, now());
            return queued;
        });
    }

    private <P> ExchangeOrder execute(Actor actor, String key, OrderAction action, UUID id, Long revision, OrderTerms terms,
            Supplier<P> prepare, Function<P, ExchangeOrder> change) {
        try {
            access.require(actor, action.feature(), action.permission(), id);
            requireKey(key);
            var principal = "user:" + actor.userId();
            var fingerprint = codec.fingerprint(action.name(), id, revision, terms);
            var repeated = tx.execute(status -> repeated(actor.clientId(), principal, key, fingerprint));
            if (repeated != null) return repeated;
            var prepared = prepare.get();
            return tx.execute(status -> {
                receipts.lock(actor.clientId(), principal, key);
                var concurrent = repeated(actor.clientId(), principal, key, fingerprint);
                if (concurrent != null) return concurrent;
                var order = change.apply(prepared);
                receipts.save(actor.clientId(), principal, key, new Receipts.Receipt(fingerprint, order.id()), now());
                return order;
            });
        } catch (ExchangeProblem problem) {
            audit.refused(actor, action, id, problem.kind() == ExchangeProblem.Kind.FORBIDDEN, problem.code());
            throw problem;
        }
    }

    /** A repeated request gets the order as it is now, not a copy of the first answer. */
    private ExchangeOrder repeated(UUID clientId, String principal, String key, String fingerprint) {
        var receipt = receipts.find(clientId, principal, key);
        if (receipt.isEmpty()) return null;
        if (!receipt.get().fingerprint().equals(fingerprint)) throw ExchangeProblem.conflict("IDEMPOTENCY_CONFLICT");
        return orders.find(clientId, receipt.get().orderId()).orElseThrow();
    }
    private ExchangeOrder current(Actor actor, UUID id, long revision) {
        var order = tx.execute(status -> orders.find(actor.clientId(), id).orElse(null));
        if (order == null) throw OrderQueries.notFound();
        order.requireRevision(revision);
        return order;
    }
    private ExchangeOrder locked(Actor actor, UUID id, long revision) {
        var order = orders.lock(actor.clientId(), id).orElseThrow(OrderQueries::notFound);
        order.requireRevision(revision);
        return order;
    }
    static void requireKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) throw ExchangeProblem.invalid("INVALID_IDEMPOTENCY_KEY");
    }
    /** PostgreSQL keeps microseconds. */
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
}
