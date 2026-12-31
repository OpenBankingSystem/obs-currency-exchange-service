package ua.obs.exchange.infrastructure.persistence;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.exchange.application.OrderStore;
import ua.obs.exchange.domain.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JpaOrderStore implements OrderStore {
    private final OrderJpaRepository orders;
    private final HistoryJpaRepository history;
    private final EvidenceJpaRepository evidence;
    private final JsonMapper json;

    JpaOrderStore(OrderJpaRepository orders, HistoryJpaRepository history, EvidenceJpaRepository evidence, JsonMapper json) {
        this.orders = orders; this.history = history; this.evidence = evidence; this.json = json;
    }

    @Override public ExchangeOrder insert(ExchangeOrder draft) {
        var row = new OrderEntity();
        row.clientId = draft.clientId(); row.createdBy = draft.createdBy(); row.createdAt = draft.createdAt();
        return domain(save(row, draft));
    }
    @Override public void update(ExchangeOrder order) { save(orders.findById(order.id()).orElseThrow(), order); }

    private OrderEntity save(OrderEntity row, ExchangeOrder order) {
        row.dealType = order.terms().dealType(); row.documentNumber = order.terms().documentNumber(); row.terms = write(order.terms());
        row.state = order.state(); row.revision = order.revision();
        var signed = order.signed();
        row.signedContent = signed == null ? null : signed.content(); row.contentHash = signed == null ? null : signed.hash();
        row.debitIban = signed == null ? null : signed.debitIban(); row.creditIban = signed == null ? null : signed.creditIban();
        row.indication = write(order.indication()); row.signing = write(order.signing()); row.execution = write(order.execution());
        row.expectedValueDate = order.expectedValueDate(); row.bankOrderId = order.bankOrderId(); row.failureCode = order.failureCode();
        row.updatedAt = order.updatedAt();
        try { return orders.saveAndFlush(row); }
        catch (DataIntegrityViolationException violation) {
            if (String.valueOf(violation.getMostSpecificCause().getMessage()).contains("orders_document_number")) throw ExchangeProblem.conflict("DOCUMENT_NUMBER_USED");
            throw violation;
        }
    }

    @Override public Optional<ExchangeOrder> find(UUID clientId, UUID id) { return orders.findByIdAndClientId(id, clientId).map(this::domain); }
    @Override public Optional<ExchangeOrder> lock(UUID clientId, UUID id) { return lock(id).filter(order -> order.clientId().equals(clientId)); }
    @Override public Optional<ExchangeOrder> lock(UUID id) { return orders.lock(id).map(this::domain); }
    @Override public List<ExchangeOrder> list(UUID clientId, OrderState state, DealType dealType, UUID before, int limit) {
        return orders.page(clientId, state, dealType, before, Limit.of(limit)).stream().map(this::domain).toList();
    }
    @Override public void record(UUID orderId, HistoryEntry entry) { history.save(new HistoryEntity(orderId, entry)); }
    @Override public List<HistoryEntry> history(UUID orderId) {
        return history.findByOrderIdOrderById(orderId).stream().map(HistoryEntity::toDomain).toList();
    }
    @Override public void saveEvidence(UUID orderId, SigningEvidence value) {
        var row = new EvidenceEntity();
        row.orderId = orderId; row.requestId = value.requestId(); row.signedContent = value.signedContent(); row.signingHash = value.signingHash();
        row.matrixSessionId = value.matrixSessionId(); row.matrixRevision = value.matrixRevision();
        row.signatures = write(value.signatures()); row.testApprovals = write(value.testApprovals()); row.testSigning = value.testSigning();
        evidence.save(row);
    }
    @Override public SigningEvidence evidence(UUID orderId) {
        var row = evidence.findById(orderId).orElseThrow();
        return new SigningEvidence(row.requestId, row.signedContent, row.signingHash, row.matrixSessionId, row.matrixRevision,
                Arrays.asList(json.readValue(row.signatures, SigningEvidence.Signature[].class)),
                Arrays.asList(json.readValue(row.testApprovals, SigningEvidence.TestApproval[].class)), row.testSigning);
    }

    private ExchangeOrder domain(OrderEntity row) {
        return new ExchangeOrder(row.id, row.clientId, row.createdBy, read(row.terms, OrderTerms.class), row.state, row.revision,
                row.signedContent == null ? null : new SignedTerms(row.signedContent, row.contentHash, row.debitIban, row.creditIban),
                read(row.indication, Indication.class), read(row.signing, SigningRequest.class), row.expectedValueDate, row.bankOrderId,
                read(row.execution, Execution.class), row.failureCode, row.createdAt, row.updatedAt);
    }
    private String write(Object value) { return value == null ? null : json.writeValueAsString(value); }
    private <T> T read(String value, Class<T> type) { return value == null ? null : json.readValue(value, type); }
}
