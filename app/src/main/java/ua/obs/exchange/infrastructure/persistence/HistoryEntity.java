package ua.obs.exchange.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import ua.obs.exchange.domain.HistoryEntry;
import ua.obs.exchange.domain.OrderState;

@Entity @Table(name = "order_history", schema = "exchange")
class HistoryEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(name = "history_id") Long id;
    @Column(name = "order_id", nullable = false) UUID orderId;
    @Column(nullable = false) long revision;
    @Enumerated(EnumType.STRING) @Column(name = "from_state", length = 16) OrderState from;
    @Enumerated(EnumType.STRING) @Column(name = "to_state", nullable = false, length = 16) OrderState to;
    @Column(nullable = false, length = 32) String operation;
    @Column(nullable = false) String actor;
    @Column(length = 64) String code;
    @Column(name = "occurred_at", nullable = false) Instant at;
    protected HistoryEntity() { }
    HistoryEntity(UUID orderId, HistoryEntry entry) {
        this.orderId = orderId; revision = entry.revision(); from = entry.from(); to = entry.to();
        operation = entry.operation(); actor = entry.actor(); code = entry.code(); at = entry.at();
    }
    HistoryEntry toDomain() { return new HistoryEntry(revision, from, to, operation, actor, code, at); }
}
