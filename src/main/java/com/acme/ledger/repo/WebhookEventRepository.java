package com.acme.ledger.repo;

import com.acme.ledger.domain.entities.WebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WebhookEventRepository extends JpaRepository<WebhookEvent, UUID> {
    Optional<WebhookEvent> findByEventId(String eventId);
    @Query(value = """
        SELECT CAST(id AS VARCHAR), tenant_id 
        FROM webhook_event 
        WHERE status IN ('RECEIVED', 'FAILED') 
          AND attempts < :maxAttempts 
          AND updated_at < :cutoff 
        ORDER BY received_at ASC 
        LIMIT 100
        """, nativeQuery = true)
    List<String[]> findPending(@Param("maxAttempts") int maxAttempts, @Param("cutoff") OffsetDateTime cutoff);
}
    