package ua.obs.exchange.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ua.obs.exchange.domain.DealType;
import ua.obs.exchange.domain.OrderState;

interface OrderJpaRepository extends JpaRepository<OrderEntity, UUID> {
    Optional<OrderEntity> findByIdAndClientId(UUID id, UUID clientId);

    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select o from OrderEntity o where o.id = :id")
    Optional<OrderEntity> lock(@Param("id") UUID id);

    @Query("""
            select o from OrderEntity o where o.clientId = :client and (:state is null or o.state = :state)
              and (:deal is null or o.dealType = :deal) and (cast(:before as uuid) is null or o.id < :before) order by o.id desc""")
    List<OrderEntity> page(@Param("client") UUID client, @Param("state") OrderState state, @Param("deal") DealType deal,
            @Param("before") UUID before, Limit limit);
}
