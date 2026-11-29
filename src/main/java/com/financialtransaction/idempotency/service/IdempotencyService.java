package com.financialtransaction.idempotency.service;

import com.financialtransaction.idempotency.entity.IdempotencyRecord;
import com.financialtransaction.idempotency.entity.IdempotencyStatus;
import com.financialtransaction.idempotency.repository.IdempotencyRecordRepository;
import com.financialtransaction.user.entity.User;
import com.financialtransaction.user.repository.UserRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
public class IdempotencyService {

    private final IdempotencyRecordRepository repository;
    private final UserRepository userRepository;

    public IdempotencyService(
            IdempotencyRecordRepository repository,
            UserRepository userRepository
    ) {
        this.repository = repository;
        this.userRepository = userRepository;
    }

    @Transactional(
            propagation = Propagation.REQUIRES_NEW,
            readOnly = true
    )
    public Optional<IdempotencyRecord> findByKey(String idempotencyKey) {
        return repository.findByIdempotencyKey(idempotencyKey);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IdempotencyRecord createInProgress(
            String idempotencyKey,
            String requestHash,
            String transactionId,
            Long userId
    ) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalStateException(
                        "User not found: " + userId
                ));

        IdempotencyRecord record = new IdempotencyRecord();

        record.setIdempotencyKey(idempotencyKey);
        record.setRequestHash(requestHash);
        record.setTransactionId(transactionId);
        record.setUser(user);
        record.setStatus(IdempotencyStatus.IN_PROGRESS);

        return repository.saveAndFlush(record);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleted(
            String idempotencyKey,
            Long userId,
            String responseBody
    ) {

        IdempotencyRecord record = getRecordForUpdate(
                idempotencyKey,
                userId
        );

        if (record.getStatus() != IdempotencyStatus.IN_PROGRESS) {
            throw new IllegalStateException(
                    "Only IN_PROGRESS records can be marked COMPLETED"
            );
        }

        record.setResponseBody(responseBody);
        record.setStatus(IdempotencyStatus.COMPLETED);

        repository.save(record);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(
            String idempotencyKey,
            Long userId
    ) {

        IdempotencyRecord record = getRecordForUpdate(
                idempotencyKey,
                userId
        );

        if (record.getStatus() != IdempotencyStatus.IN_PROGRESS) {
            throw new IllegalStateException(
                    "Only IN_PROGRESS records can be marked FAILED"
            );
        }

        record.setStatus(IdempotencyStatus.FAILED);

        repository.save(record);
    }

    private IdempotencyRecord getRecordForUpdate(
            String idempotencyKey,
            Long userId
    ) {

        IdempotencyRecord record =
                repository.findByIdempotencyKeyForUpdate(idempotencyKey)
                        .orElseThrow(() -> new IllegalStateException(
                                "Idempotency record not found"
                        ));

        verifyOwnership(record, userId);

        return record;
    }

    private void verifyOwnership(
            IdempotencyRecord record,
            Long userId
    ) {

        if (record.getUser() == null
                || !record.getUser().getId().equals(userId)) {

            throw new AccessDeniedException(
                    "Idempotency key cannot be used by this user"
            );
        }
    }
}