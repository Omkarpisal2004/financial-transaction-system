package com.financialtransaction.outbox.service;

import com.financialtransaction.audit.entity.AuditLog;
import com.financialtransaction.audit.repository.AuditLogRepository;
import com.financialtransaction.outbox.entity.OutboxEvent;
import com.financialtransaction.outbox.entity.OutboxStatus;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class OutboxProcessingService {

    private final OutboxEventRepository outboxEventRepository;
    private final AuditLogRepository auditLogRepository;
    private static final int MAX_ATTEMPTS = 5;

    @Transactional
    public boolean processEvent(Long eventId) {

        OutboxEvent event = outboxEventRepository.findByIdForUpdate(eventId)
                .orElseThrow(() ->
                        new IllegalArgumentException("Outbox event not found: " + eventId)
                );

        if (event.getStatus() != OutboxStatus.PENDING) {
            return false;
        }

        event.setStatus(OutboxStatus.PROCESSING);
        event.setLastAttemptAt(LocalDateTime.now());

        AuditLog auditLog = new AuditLog(
                event.getUserId(),
                event.getAction(),
                event.getTransactionId(),
                event.getResult(),
                event.getDetails()
        );

        auditLogRepository.save(auditLog);

        event.setStatus(OutboxStatus.PROCESSED);
        event.setProcessedAt(LocalDateTime.now());
        event.setLastError(null);

        outboxEventRepository.save(event);

        return true;
    }
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Long eventId, String errorMessage) {

        OutboxEvent event = outboxEventRepository.findByIdForUpdate(eventId)
                .orElseThrow(() ->
                        new IllegalArgumentException("Outbox event not found: " + eventId)
                );

        if (event.getStatus() != OutboxStatus.PENDING) {
            return;
        }

        event.setAttempts(event.getAttempts() + 1);
        event.setLastAttemptAt(LocalDateTime.now());
        event.setLastError(errorMessage);

        if (event.getAttempts() >= MAX_ATTEMPTS) {
            event.setStatus(OutboxStatus.FAILED);
        } else {
            long delayMinutes = (long) Math.pow(2, event.getAttempts() - 1);

            event.setNextAttemptAt(
                    LocalDateTime.now().plusMinutes(delayMinutes)
            );
        }

        outboxEventRepository.save(event);
    }
}