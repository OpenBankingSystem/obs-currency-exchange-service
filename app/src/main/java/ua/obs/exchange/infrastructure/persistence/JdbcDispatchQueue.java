package ua.obs.exchange.infrastructure.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.exchange.application.DispatchQueue;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcDispatchQueue implements DispatchQueue {
    private final JdbcClient sql;
    JdbcDispatchQueue(JdbcClient sql) { this.sql = sql; }

    @Override public void enqueue(UUID orderId, Instant now) {
        sql.sql("""
                INSERT INTO exchange.dispatches (order_id, state, attempts, available_at) VALUES (?, 'PENDING', 0, ?)
                ON CONFLICT (order_id) DO UPDATE SET state = 'PENDING', attempts = 0, available_at = excluded.available_at,
                    lease_token = NULL, lease_until = NULL""").params(orderId, Timestamp.from(now)).update();
    }
    @Override public Optional<Lease> claim(Instant now, Instant leaseUntil) {
        return sql.sql("""
                UPDATE exchange.dispatches SET state = 'LEASED', attempts = attempts + 1, lease_token = :token, lease_until = :until
                WHERE order_id = (SELECT order_id FROM exchange.dispatches
                    WHERE (state = 'PENDING' AND available_at <= :now) OR (state = 'LEASED' AND lease_until <= :now)
                    ORDER BY available_at, order_id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING order_id, lease_token, attempts, submitted""")
                .param("token", UUID.randomUUID()).param("until", Timestamp.from(leaseUntil)).param("now", Timestamp.from(now))
                .query((row, n) -> new Lease(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getInt(3), row.getBoolean(4))).optional();
    }
    @Override public boolean holds(Lease lease, Instant now) {
        return sql.sql("SELECT 1 FROM exchange.dispatches WHERE order_id = ? AND lease_token = ? AND lease_until > ? FOR UPDATE")
                .params(lease.orderId(), lease.token(), Timestamp.from(now)).query(Integer.class).optional().isPresent();
    }
    @Override public boolean startSubmission(Lease lease, Instant now, Instant leaseUntil) {
        return sql.sql("UPDATE exchange.dispatches SET submitted = TRUE, lease_until = ? WHERE order_id = ? AND lease_token = ? AND lease_until > ?")
                .params(Timestamp.from(leaseUntil), lease.orderId(), lease.token(), Timestamp.from(now)).update() == 1;
    }
    @Override public boolean lockSubmitted(UUID orderId) {
        return sql.sql("SELECT submitted FROM exchange.dispatches WHERE order_id = ? FOR UPDATE").param(orderId).query(Boolean.class).optional().orElse(false);
    }
    @Override public void finish(UUID orderId) {
        sql.sql("UPDATE exchange.dispatches SET state = 'DONE', lease_token = NULL, lease_until = NULL WHERE order_id = ?").param(orderId).update();
    }
    @Override public void retryAt(Lease lease, Instant when) {
        sql.sql("UPDATE exchange.dispatches SET state = 'PENDING', available_at = ?, lease_token = NULL, lease_until = NULL WHERE order_id = ? AND lease_token = ?")
                .params(Timestamp.from(when), lease.orderId(), lease.token()).update();
    }
    @Override public void done(Lease lease) {
        sql.sql("UPDATE exchange.dispatches SET state = 'DONE', lease_token = NULL, lease_until = NULL WHERE order_id = ? AND lease_token = ?")
                .params(lease.orderId(), lease.token()).update();
    }
}
