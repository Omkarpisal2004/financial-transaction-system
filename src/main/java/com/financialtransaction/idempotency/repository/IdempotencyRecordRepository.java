package com.financialtransaction.idempotency.repository;

import com.financialtransaction.idempotency.entity.IdempotencyRecord;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface IdempotencyRecordRepository
        extends JpaRepository<IdempotencyRecord, Long> {

    // Global lookup: required to detect keys owned by another user.
    Optional<IdempotencyRecord> findByIdempotencyKey(
            String idempotencyKey
    );

    boolean existsByIdempotencyKey(String idempotencyKey);

    // Owner-specific lookup.
    Optional<IdempotencyRecord> findByIdempotencyKeyAndUser_Id(
            String idempotencyKey,
            Long userId
    );

    // Existing global pessimistic lock.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i
            FROM IdempotencyRecord i
            WHERE i.idempotencyKey = :idempotencyKey
            """)
    Optional<IdempotencyRecord> findByIdempotencyKeyForUpdate(
            @Param("idempotencyKey") String idempotencyKey
    );

    // Owner-specific pessimistic lock.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i
            FROM IdempotencyRecord i
            WHERE i.idempotencyKey = :idempotencyKey
            AND i.user.id = :userId
            """)
    Optional<IdempotencyRecord> findByIdempotencyKeyAndUserIdForUpdate(
            @Param("idempotencyKey") String idempotencyKey,
            @Param("userId") Long userId
    );
}