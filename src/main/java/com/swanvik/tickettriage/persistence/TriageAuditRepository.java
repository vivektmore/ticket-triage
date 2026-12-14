package com.swanvik.tickettriage.persistence;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TriageAuditRepository extends JpaRepository<TriageAuditEntity, Long> {
    List<TriageAuditEntity> findByExternalTicketIdOrderByCreatedAtAscIdAsc(String externalTicketId);
}
