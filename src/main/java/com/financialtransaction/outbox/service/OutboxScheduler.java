package com.financialtransaction.outbox.service;

import com.financialtransaction.outbox.entity.OutboxEvent;
import com.financialtransaction.outbox.entity.OutboxStatus;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxScheduler {

    private final OutboxEventRepository outboxEventRepository;
    private final OutboxProcessingService outboxProcessingService;

    @Scheduled(fixedDelayString = "${outbox.processing.interval-ms:30000}")
    public void processPendingEvents() {

        List<OutboxEvent> pendingEvents =
                outboxEventRepository
                        .findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
                                OutboxStatus.PENDING,
                                LocalDateTime.now()
                        );

        for (OutboxEvent event : pendingEvents) {

            try {
                outboxProcessingService.processEvent(event.getId());

            } catch (RuntimeException exception) {

                log.error(
                        "Failed to process outbox event ID: {}",
                        event.getId(),
                        exception
                );

                try {
                    outboxProcessingService.recordFailure(
                            event.getId(),
                            exception.getMessage()
                    );

                } catch (RuntimeException failureException) {

                    log.error(
                            "Failed to record failure for outbox event ID: {}",
                            event.getId(),
                            failureException
                    );
                }
            }
        }
    }
}