package ua.obs.exchange.infrastructure.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface EvidenceJpaRepository extends JpaRepository<EvidenceEntity, UUID> { }
