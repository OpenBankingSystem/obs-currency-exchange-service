package ua.obs.exchange.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.exchange.domain.DealType;
import ua.obs.exchange.domain.ExchangeOrder;
import ua.obs.exchange.domain.HistoryEntry;
import ua.obs.exchange.domain.OrderState;
import ua.obs.exchange.domain.SigningEvidence;

public interface OrderStore {
    /** Assigns the ID. Throws CONFLICT when a live order already uses the document number. */
    ExchangeOrder insert(ExchangeOrder draft);
    void update(ExchangeOrder order);
    Optional<ExchangeOrder> find(UUID clientId, UUID id);
    Optional<ExchangeOrder> lock(UUID clientId, UUID id);
    Optional<ExchangeOrder> lock(UUID id);
    /** Newest first, strictly older than the given ID. */
    List<ExchangeOrder> list(UUID clientId, OrderState state, DealType dealType, UUID before, int limit);
    void record(UUID orderId, HistoryEntry entry);
    List<HistoryEntry> history(UUID orderId);
    void saveEvidence(UUID orderId, SigningEvidence evidence);
    SigningEvidence evidence(UUID orderId);
}
