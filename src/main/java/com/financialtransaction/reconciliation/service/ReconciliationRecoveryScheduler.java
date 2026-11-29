package com.financialtransaction.reconciliation.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReconciliationRecoveryScheduler {

    @Value("${reconciliation.recovery.stale-after-minutes:15}")
    private long staleAfterMinutes;

    private final ReconciliationRunService runService;

    @Scheduled(
            fixedDelayString = "${reconciliation.recovery.interval-ms:60000}"
    )
    public void recoverStaleRuns() {

        try {
            LocalDateTime cutoff =
                    LocalDateTime.now().minus(Duration.ofMinutes(staleAfterMinutes));
            int recoveredCount =
                    runService.recoverStaleProcessingRuns(cutoff);

            if (recoveredCount > 0) {
                log.warn(
                        "Recovered {} stale reconciliation runs",
                        recoveredCount
                );
            }

        } catch (RuntimeException exception) {
            log.error(
                    "Failed to recover stale reconciliation runs",
                    exception
            );
        }
    }
}