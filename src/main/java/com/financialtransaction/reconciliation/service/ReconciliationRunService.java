package com.financialtransaction.reconciliation.service;

import com.financialtransaction.reconciliation.entity.Reconciliation;
import com.financialtransaction.reconciliation.repository.ReconciliationRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.time.LocalDateTime;

import java.time.LocalDateTime;

@Service
public class ReconciliationRunService {

    private final ReconciliationRunRepository runRepository;

    public ReconciliationRunService(
            ReconciliationRunRepository runRepository
    ) {
        this.runRepository = runRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long createRunningRun() {

        Reconciliation run = new Reconciliation();

        run.setStartedAt(LocalDateTime.now());
        run.setStatus(Reconciliation.RunStatus.RUNNING);

        Reconciliation savedRun = runRepository.saveAndFlush(run);

        return savedRun.getId();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(Long runId) {

        Reconciliation run = runRepository.findByIdForUpdate(runId)
                .orElseThrow(() ->
                        new IllegalStateException(
                                "Reconciliation run not found: " + runId
                        )
                );

        if (run.getStatus() != Reconciliation.RunStatus.PROCESSING) {
            throw new IllegalStateException(
                    "Only PROCESSING runs can be marked FAILED. "
                            + "Current status: " + run.getStatus()
            );
        }

        run.setStatus(Reconciliation.RunStatus.FAILED);
        run.setCompletedAt(LocalDateTime.now());

        runRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void claimForProcessing(Long runId) {

        Reconciliation run = runRepository.findByIdForUpdate(runId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Reconciliation run not found: " + runId
                        )
                );

        if (run.getStatus() != Reconciliation.RunStatus.RUNNING) {
            throw new IllegalStateException(
                    "Only RUNNING runs can be claimed. Current status: "
                            + run.getStatus()
            );
        }

        run.setStatus(Reconciliation.RunStatus.PROCESSING);
        run.setProcessingStartedAt(LocalDateTime.now());

        runRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int recoverStaleProcessingRuns(LocalDateTime cutoff) {

        int recoveredCount = 0;

        // Recover stale PROCESSING runs
        List<Reconciliation> processingCandidates =
                runRepository.findByStatusAndProcessingStartedAtBefore(
                        Reconciliation.RunStatus.PROCESSING,
                        cutoff
                );

        for (Reconciliation candidate : processingCandidates) {

            Reconciliation run = runRepository.findByIdForUpdate(candidate.getId())
                    .orElse(null);

            if (run == null) {
                continue;
            }

            if (run.getStatus() != Reconciliation.RunStatus.PROCESSING) {
                continue;
            }

            if (run.getProcessingStartedAt() == null
                    || !run.getProcessingStartedAt().isBefore(cutoff)) {
                continue;
            }

            run.setStatus(Reconciliation.RunStatus.FAILED);
            run.setCompletedAt(LocalDateTime.now());

            runRepository.save(run);
            recoveredCount++;
        }

        // Recover stale RUNNING runs
        List<Reconciliation> runningCandidates =
                runRepository.findByStatusAndStartedAtBefore(
                        Reconciliation.RunStatus.RUNNING,
                        cutoff
                );

        for (Reconciliation candidate : runningCandidates) {

            Reconciliation run = runRepository.findByIdForUpdate(candidate.getId())
                    .orElse(null);

            if (run == null) {
                continue;
            }

            if (run.getStatus() != Reconciliation.RunStatus.RUNNING) {
                continue;
            }

            if (run.getStartedAt() == null
                    || !run.getStartedAt().isBefore(cutoff)) {
                continue;
            }

            run.setStatus(Reconciliation.RunStatus.FAILED);
            run.setCompletedAt(LocalDateTime.now());

            runRepository.save(run);
            recoveredCount++;
        }

        return recoveredCount;
    }
}