package ua.obs.exchange.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Exchange order of one company. Every lifecycle step returns the next revision; the terms change only in DRAFT. */
public record ExchangeOrder(UUID id, UUID clientId, UUID createdBy, OrderTerms terms, OrderState state, long revision,
        SignedTerms signed, Indication indication, SigningRequest signing, LocalDate expectedValueDate, String bankOrderId,
        Execution execution, String failureCode, Instant createdAt, Instant updatedAt) {
    public static final String ATTEMPTS_EXHAUSTED = "DISPATCH_ATTEMPTS_EXHAUSTED";

    public static ExchangeOrder draft(UUID clientId, UUID author, OrderTerms terms, Instant now) {
        return new ExchangeOrder(null, clientId, author, terms, OrderState.DRAFT, 1, null, null, null, null, null, null, null, now, now);
    }

    public ExchangeOrder replace(OrderTerms next, Instant now) {
        require(OrderState.DRAFT);
        return new ExchangeOrder(id, clientId, createdBy, next, state, revision + 1, null, null, null, null, null, null, null, createdAt, now);
    }
    public ExchangeOrder ready(SignedTerms content, Indication estimate, Instant now) {
        require(OrderState.DRAFT);
        return new ExchangeOrder(id, clientId, createdBy, terms, OrderState.READY, revision + 1, content, estimate, null, null, null, null, null, createdAt, now);
    }
    /** The signature covers this revision, so opening a request does not change it. */
    public ExchangeOrder signing(SigningRequest request, Instant now) {
        require(OrderState.READY);
        return new ExchangeOrder(id, clientId, createdBy, terms, state, revision, signed, indication, request, null, null, null, null, createdAt, now);
    }
    public ExchangeOrder authorize(UUID requestId, Instant now) {
        require(OrderState.READY);
        if (signing == null || !signing.requestId().equals(requestId)) throw ExchangeProblem.conflict("SIGNING_REQUEST_CHANGED");
        return next(OrderState.AUTHORIZED, null, now);
    }
    public ExchangeOrder queue(Indication estimate, LocalDate valueDate, Instant now) {
        if (state != OrderState.AUTHORIZED && !retryable()) throw ExchangeProblem.conflict(state == OrderState.FAILED ? "ORDER_NOT_RETRYABLE" : "INVALID_ORDER_STATE");
        return new ExchangeOrder(id, clientId, createdBy, terms, OrderState.QUEUED, revision + 1, signed, estimate, signing, valueDate, null, null, null, createdAt, now);
    }
    public ExchangeOrder sending(Instant now) {
        if (state != OrderState.QUEUED && state != OrderState.SENDING) throw ExchangeProblem.conflict("INVALID_ORDER_STATE");
        return next(OrderState.SENDING, null, now);
    }
    public ExchangeOrder accepted(String bankId, Instant now) {
        require(OrderState.SENDING);
        return new ExchangeOrder(id, clientId, createdBy, terms, OrderState.IN_BANK, revision + 1, signed, indication, signing, expectedValueDate, bankId, null, null, createdAt, now);
    }
    public ExchangeOrder requeue(Instant now) { require(OrderState.SENDING); return next(OrderState.QUEUED, null, now); }
    /** Refused before the bank took the order: nothing was exchanged. */
    public ExchangeOrder fail(String code, Instant now) { require(OrderState.SENDING); return next(OrderState.FAILED, code, now); }
    public ExchangeOrder executed(Execution result, Instant now) {
        require(OrderState.IN_BANK);
        return new ExchangeOrder(id, clientId, createdBy, terms, OrderState.EXECUTED, revision + 1, signed, indication, signing, expectedValueDate, bankOrderId, result, null, createdAt, now);
    }
    public ExchangeOrder rejected(String code, Instant now) { require(OrderState.IN_BANK); return next(OrderState.REJECTED, code, now); }
    public ExchangeOrder cancel(Instant now) {
        if (state != OrderState.DRAFT && state != OrderState.READY && state != OrderState.AUTHORIZED) throw ExchangeProblem.conflict("INVALID_ORDER_STATE");
        return next(OrderState.CANCELLED, null, now);
    }

    /** Only an unknown outcome may be sent again; the bank deduplicates by the order ID. */
    public boolean retryable() { return state == OrderState.FAILED && ATTEMPTS_EXHAUSTED.equals(failureCode); }
    public void require(OrderState expected) { if (state != expected) throw ExchangeProblem.conflict("INVALID_ORDER_STATE"); }
    public void requireRevision(long expected) { if (revision != expected) throw ExchangeProblem.conflict("REVISION_CONFLICT"); }

    private ExchangeOrder next(OrderState to, String code, Instant now) {
        return new ExchangeOrder(id, clientId, createdBy, terms, to, revision + 1, signed, indication, signing, expectedValueDate, bankOrderId, execution, code, createdAt, now);
    }
}
