package ua.obs.exchange.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.exchange.domain.*;

/** Final decisions of the bank. An event ID is remembered forever and cannot be reused for other content. */
@Service
public class BankResults {
    private static final String PRINCIPAL = "bank-event";
    public record Executed(BigDecimal rate, long debitedMinor, long creditedMinor, Long commissionMinor, String commissionCurrency, LocalDate valueDate, Instant executedAt) { }
    private final OrderStore orders;
    private final OrderJournal journal;
    private final Receipts receipts;
    private final OrderCodec codec;
    private final Clock clock;

    public BankResults(OrderStore orders, OrderJournal journal, Receipts receipts, OrderCodec codec, Clock clock) {
        this.orders = orders; this.journal = journal; this.receipts = receipts; this.codec = codec; this.clock = clock;
    }

    /** Exactly one of executed and rejectionCode is set. */
    @Transactional
    public ExchangeOrder report(String workload, String eventId, UUID clientId, UUID orderId, String bankOrderId, Executed executed, String rejectionCode) {
        OrderCommands.requireKey(eventId);
        if ((executed == null) == (rejectionCode == null)) throw ExchangeProblem.invalid("RESULT_REQUIRED");
        if (rejectionCode != null && !rejectionCode.matches("[A-Z][A-Z0-9_]{1,63}")) throw ExchangeProblem.invalid("INVALID_REJECTION_CODE");
        var fingerprint = codec.fingerprint(orderId, bankOrderId, executed, rejectionCode);
        receipts.lock(clientId, PRINCIPAL, eventId);
        var known = receipts.find(clientId, PRINCIPAL, eventId);
        if (known.isPresent()) {
            if (!known.get().fingerprint().equals(fingerprint)) throw ExchangeProblem.conflict("EVENT_ID_REUSED");
            return orders.find(clientId, orderId).orElseThrow();
        }
        var order = orders.lock(clientId, orderId).orElseThrow(OrderQueries::notFound);
        // The bank may finish before its acceptance is stored here; the connector then repeats the event.
        if (order.state() == OrderState.QUEUED || order.state() == OrderState.SENDING || order.retryable()) throw ExchangeProblem.conflict("ACCEPTANCE_NOT_RECORDED");
        if (!bankOrderId.equals(order.bankOrderId())) throw ExchangeProblem.conflict("BANK_ORDER_ID_MISMATCH");
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var next = executed == null ? order.rejected(rejectionCode, now)
                : order.executed(Execution.of(order.terms(), executed.rate(), executed.debitedMinor(), executed.creditedMinor(), executed.commissionMinor(),
                        executed.commissionCurrency(), executed.valueDate(), executed.executedAt()), now);
        var saved = journal.byBank(workload, executed == null ? OrderAction.REJECTED : OrderAction.EXECUTED, order, next, rejectionCode);
        receipts.save(clientId, PRINCIPAL, eventId, new Receipts.Receipt(fingerprint, orderId), now);
        return saved;
    }
}
