package ua.obs.exchange.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ua.obs.exchange.domain.DealType;
import ua.obs.exchange.domain.OrderState;

@Entity @Table(name = "orders", schema = "exchange")
class OrderEntity {
    @Id @Generated @ColumnDefault("uuidv7()") @Column(name = "order_id") UUID id;
    @Column(name = "client_id", nullable = false, updatable = false) UUID clientId;
    @Column(name = "created_by", nullable = false, updatable = false) UUID createdBy;
    @Enumerated(EnumType.STRING) @Column(name = "deal_type", nullable = false, length = 8) DealType dealType;
    @Column(name = "document_number", nullable = false, length = 32) String documentNumber;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable = false, columnDefinition = "jsonb") String terms;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16) OrderState state;
    @Column(nullable = false) long revision;
    @Column(name = "signed_content") byte[] signedContent;
    @Column(name = "content_hash", length = 64) String contentHash;
    @Column(name = "debit_iban", length = 34) String debitIban;
    @Column(name = "credit_iban", length = 34) String creditIban;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") String indication;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") String signing;
    @Column(name = "expected_value_date") LocalDate expectedValueDate;
    @Column(name = "bank_order_id") String bankOrderId;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") String execution;
    @Column(name = "failure_code", length = 64) String failureCode;
    @Column(name = "created_at", nullable = false, updatable = false) Instant createdAt;
    @Column(name = "updated_at", nullable = false) Instant updatedAt;
    protected OrderEntity() { }
}
