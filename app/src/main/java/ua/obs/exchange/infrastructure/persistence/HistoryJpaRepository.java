package ua.obs.exchange.infrastructure.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface HistoryJpaRepository extends JpaRepository<HistoryEntity, Long> {
    List<HistoryEntity> findByOrderIdOrderById(UUID orderId);
}
