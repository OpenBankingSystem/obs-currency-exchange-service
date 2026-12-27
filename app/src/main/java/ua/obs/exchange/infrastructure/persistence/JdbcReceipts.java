package ua.obs.exchange.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.exchange.application.Receipts;

/** Advisory locks serialize the same key across replicas; the lock ends with the transaction. */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcReceipts implements Receipts {
    private final JdbcClient sql;
    JdbcReceipts(JdbcClient sql) { this.sql = sql; }

    @Override public void lock(UUID clientId, String principal, String key) {
        sql.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))").param("exchange:" + clientId + ":" + principal + ":" + key).query(Integer.class).single();
    }
    @Override public Optional<Receipt> find(UUID clientId, String principal, String key) {
        return sql.sql("SELECT fingerprint, order_id FROM exchange.request_receipts WHERE client_id = ? AND principal = ? AND request_key = ?")
                .params(clientId, principal, key).query((row, n) -> new Receipt(row.getString(1), row.getObject(2, UUID.class))).optional();
    }
    @Override public void save(UUID clientId, String principal, String key, Receipt receipt, Instant now) {
        sql.sql("INSERT INTO exchange.request_receipts (client_id, principal, request_key, fingerprint, order_id, created_at) VALUES (?, ?, ?, ?, ?, ?)")
                .params(clientId, principal, key, receipt.fingerprint(), receipt.orderId(), Timestamp.from(now)).update();
    }
}
