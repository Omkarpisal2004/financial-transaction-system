package com.financialtransaction.reconciliation.service;

import com.financialtransaction.reconciliation.dto.ReconciliationReport;
import org.springframework.stereotype.Service;


@Service
public class ReconciliationService {

    private final ReconciliationRunService runService;
    private final ReconciliationProcessingService processingService;

    public ReconciliationService(
            ReconciliationRunService runService,
            ReconciliationProcessingService processingService
    ) {
        this.runService = runService;
        this.processingService = processingService;
    }

    public ReconciliationReport reconcileTransfers() {



        // Step 1: Independently persist RUNNING status.
        Long runId = runService.createRunningRun();

        boolean claimed = false;

        try {

            // Step 2: Atomically claim the run.
            runService.claimForProcessing(runId);
            claimed = true;

            // Step 3: Execute reconciliation in its own transaction.
            return processingService.process(runId);

        } catch (RuntimeException exception) {

            // Step 4: Mark FAILED only if this request claimed the run.
            if (claimed) {
                try {
                    runService.markFailed(runId);
                } catch (RuntimeException statusException) {

                    // Preserve the original reconciliation failure.
                    exception.addSuppressed(statusException);
                }
            }

            // Step 5: Propagate original failure.
            throw exception;
        }
    }
}