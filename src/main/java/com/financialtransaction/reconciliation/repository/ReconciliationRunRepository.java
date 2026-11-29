package com.financialtransaction.reconciliation.repository;

import com.financialtransaction.reconciliation.entity.Reconciliation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ReconciliationRunRepository
        extends JpaRepository<Reconciliation, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT r
            FROM Reconciliation r
            WHERE r.id = :runId
            """)
    Optional<Reconciliation> findByIdForUpdate(
            @Param("runId") Long runId
    );

    List<Reconciliation> findByStatusAndProcessingStartedAtBefore(
            Reconciliation.RunStatus status,
            LocalDateTime cutoff
    );
    List<Reconciliation> findByStatusAndStartedAtBefore(
            Reconciliation.RunStatus status,
            LocalDateTime cutoff
    );
}