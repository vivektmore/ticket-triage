package com.swanvik.tickettriage.persistence;

import com.swanvik.tickettriage.domain.TeamQueue;
import com.swanvik.tickettriage.domain.TicketStatus;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TicketRepository extends JpaRepository<TicketEntity, Long> {

    Optional<TicketEntity> findByExternalTicketId(String externalTicketId);

    @Query("""
            SELECT t FROM TicketEntity t
            WHERE (:status IS NULL OR t.status = :status)
              AND (:teamQueue IS NULL OR t.teamQueue = :teamQueue)
            ORDER BY t.priority ASC, t.createdAt DESC
            """)
    Page<TicketEntity> findFiltered(
            @Param("status") TicketStatus status,
            @Param("teamQueue") TeamQueue teamQueue,
            Pageable pageable
    );
}
