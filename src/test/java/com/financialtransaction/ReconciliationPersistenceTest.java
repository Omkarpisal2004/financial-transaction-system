package com.financialtransaction;

import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.entity.AccountStatus;
import com.financialtransaction.account.entity.AccountType;
import com.financialtransaction.account.entity.Currency;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.reconciliation.entity.ReconciliationException;
import com.financialtransaction.reconciliation.entity.Reconciliation;
import com.financialtransaction.reconciliation.repository.ReconciliationExceptionRepository;
import com.financialtransaction.reconciliation.repository.ReconciliationRunRepository;
import com.financialtransaction.reconciliation.service.ReconciliationProcessingService;
import com.financialtransaction.reconciliation.service.ReconciliationRecoveryScheduler;
import com.financialtransaction.reconciliation.service.ReconciliationRunService;
import com.financialtransaction.reconciliation.service.ReconciliationService;
import com.financialtransaction.reconciliation.dto.ReconciliationReport;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import com.financialtransaction.user.entity.User;
import com.financialtransaction.user.entity.UserRole;
import com.financialtransaction.user.entity.UserStatus;
import com.financialtransaction.user.repository.UserRepository;

import org.springframework.jdbc.core.JdbcTemplate;


import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class ReconciliationPersistenceTest {

    @Autowired
    private ReconciliationProcessingService processingService;


    @Autowired
    private ReconciliationService reconciliationService;

    @Autowired
    private ReconciliationRunRepository runRepository;

    @Autowired
    private ReconciliationExceptionRepository exceptionRepository;

    @Autowired
    private ReconciliationRunService runService;

    @Autowired
    private ReconciliationRecoveryScheduler recoveryScheduler;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void reconciliationRun_shouldBePersistedWithCorrectExceptionCount() {

        // Arrange
        long runsBefore = runRepository.count();

        // Act
        ReconciliationReport report =
                reconciliationService.reconcileTransfers();

        // Assert: a new run was persisted
        List<Reconciliation> newRuns = runRepository.findAll(
                Sort.by(Sort.Direction.DESC, "id")
        );

        assertEquals(
                runsBefore + 1,
                newRuns.size(),
                "Exactly one new reconciliation run should be persisted"
        );

        // Identify the run created by this test.
        Reconciliation testRun = newRuns.stream()
                .filter(run -> run.getId() != null)
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError("New reconciliation run not found")
                );

        assertNotNull(testRun.getId());

        assertEquals(
                Reconciliation.RunStatus.COMPLETED,
                testRun.getStatus()
        );

        assertNotNull(testRun.getStartedAt());
        assertNotNull(testRun.getCompletedAt());

        // Verify exception records for this run.
        List<ReconciliationException> exceptions =
                exceptionRepository.findByReconciliationRunId(testRun.getId());

        assertEquals(
                testRun.getExceptionCount(),
                exceptions.size(),
                "Run exception count must match persisted exception records"
        );

        for (ReconciliationException exception : exceptions) {
            assertNotNull(exception.getId());
            assertNotNull(exception.getExceptionType());
            assertNotNull(exception.getDescription());
            assertNotNull(exception.getDetectedAt());

            assertEquals(
                    ReconciliationException.ExceptionStatus.OPEN,
                    exception.getStatus()
            );
        }

        // Verify run statistics.
        assertEquals(
                report.transfersChecked(),
                testRun.getTransfersChecked()
        );

        assertEquals(
                report.reconciledTransfers(),
                testRun.getReconciledCount()
        );
        assertEquals(
                runsBefore + 1,
                runRepository.count(),
                "Exactly one new reconciliation run should be persisted"
        );
        assertThrows(
                IllegalStateException.class,
                () -> processingService.process(testRun.getId()),
                "A completed reconciliation run must not be processed again"
        );
    }
    @Test
    void recoverStaleProcessingRuns_shouldFailOnlyStaleRuns() {

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusMinutes(15);

        // 1. Stale PROCESSING run
        Reconciliation staleProcessing = new Reconciliation();
        staleProcessing.setStatus(Reconciliation.RunStatus.PROCESSING);
        staleProcessing.setProcessingStartedAt(now.minusMinutes(30));
        staleProcessing.setStartedAt(now.minusMinutes(30));
        runRepository.save(staleProcessing);

        // 2. Recent PROCESSING run
        Reconciliation recentProcessing = new Reconciliation();
        recentProcessing.setStatus(Reconciliation.RunStatus.PROCESSING);
        recentProcessing.setProcessingStartedAt(now.minusMinutes(5));
        recentProcessing.setStartedAt(now.minusMinutes(5));
        runRepository.save(recentProcessing);

        // 3. Stale RUNNING run
        Reconciliation staleRunning = new Reconciliation();
        staleRunning.setStatus(Reconciliation.RunStatus.RUNNING);
        staleRunning.setStartedAt(now.minusMinutes(30));
        runRepository.save(staleRunning);

        // 4. Recent RUNNING run
        Reconciliation recentRunning = new Reconciliation();
        recentRunning.setStatus(Reconciliation.RunStatus.RUNNING);
        recentRunning.setStartedAt(now.minusMinutes(5));
        runRepository.save(recentRunning);

        // 5. Old COMPLETED run must remain unchanged
        Reconciliation completedRun = new Reconciliation();
        completedRun.setStatus(Reconciliation.RunStatus.COMPLETED);
        completedRun.setStartedAt(now.minusMinutes(30));
        runRepository.save(completedRun);

        runRepository.flush();

        int recoveredCount = runService.recoverStaleProcessingRuns(cutoff);

        assertEquals(2, recoveredCount);

        assertEquals(
                Reconciliation.RunStatus.FAILED,
                runRepository.findById(staleProcessing.getId()).orElseThrow().getStatus()
        );

        assertNotNull(
                runRepository.findById(staleProcessing.getId()).orElseThrow().getCompletedAt()
        );

        assertEquals(
                Reconciliation.RunStatus.PROCESSING,
                runRepository.findById(recentProcessing.getId()).orElseThrow().getStatus()
        );

        assertEquals(
                Reconciliation.RunStatus.FAILED,
                runRepository.findById(staleRunning.getId()).orElseThrow().getStatus()
        );

        assertNotNull(
                runRepository.findById(staleRunning.getId()).orElseThrow().getCompletedAt()
        );

        assertEquals(
                Reconciliation.RunStatus.RUNNING,
                runRepository.findById(recentRunning.getId()).orElseThrow().getStatus()
        );

        assertEquals(
                Reconciliation.RunStatus.COMPLETED,
                runRepository.findById(completedRun.getId()).orElseThrow().getStatus()
        );
    }

    @Test
    void scheduler_shouldRecoverStaleProcessingRuns() {

        Reconciliation staleRun = new Reconciliation();
        staleRun.setStatus(Reconciliation.RunStatus.PROCESSING);
        staleRun.setProcessingStartedAt(
                LocalDateTime.now().minusMinutes(20)
        );

        staleRun = runRepository.saveAndFlush(staleRun);

        // Invoke the actual scheduler method
        recoveryScheduler.recoverStaleRuns();

        Reconciliation recoveredRun =
                runRepository.findById(staleRun.getId()).orElseThrow();

        assertEquals(
                Reconciliation.RunStatus.FAILED,
                recoveredRun.getStatus()
        );

        assertNotNull(recoveredRun.getCompletedAt());
    }

    @Test
    void concurrentProcessingOfSameRun_shouldAllowOnlyOneRequest() throws Exception {

        // Arrange: create one PROCESSING run
        Reconciliation run = new Reconciliation();
        run.setStatus(Reconciliation.RunStatus.PROCESSING);
        run.setProcessingStartedAt(LocalDateTime.now());

        run = runRepository.saveAndFlush(run);

        Long runId = run.getId();

        ExecutorService executor = Executors.newFixedThreadPool(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            Future<Boolean> firstRequest = executor.submit(() -> {
                ready.countDown();
                start.await();

                try {
                    processingService.process(runId);
                    return true;
                } catch (IllegalStateException exception) {
                    return false;
                }
            });

            Future<Boolean> secondRequest = executor.submit(() -> {
                ready.countDown();
                start.await();

                try {
                    processingService.process(runId);
                    return true;
                } catch (IllegalStateException exception) {
                    return false;
                }
            });

            // Both threads are ready before simultaneous release
            assertTrue(ready.await(10, TimeUnit.SECONDS));

            start.countDown();

            boolean firstResult = firstRequest.get(30, TimeUnit.SECONDS);
            boolean secondResult = secondRequest.get(30, TimeUnit.SECONDS);

            // Exactly one request should succeed
            assertNotEquals(
                    firstResult,
                    secondResult,
                    "Exactly one request should process the reconciliation run"
            );

            Reconciliation finalRun =
                    runRepository.findById(runId).orElseThrow();

            assertEquals(
                    Reconciliation.RunStatus.COMPLETED,
                    finalRun.getStatus()
            );

        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }
    @Test
    void reconciliationFailure_shouldRollbackProcessingAndMarkRunFailed() {

        // 1. Create an isolated user.
        User user = new User();
        user.setName("Reconciliation Failure Test");
        user.setEmail("reconciliation-failure-" + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        // 2. Create an account with a balance but no ledger entries.
        // This deliberately creates an account reconciliation mismatch.
        Account account = new Account();
        account.setUser(user);
        account.setAccountNumber(
                "RF" + UUID.randomUUID().toString().replace("-", "").substring(0, 18)
        );
        account.setBalance(new java.math.BigDecimal("123.4500"));
        account.setCurrency(Currency.INR);
        account.setStatus(AccountStatus.ACTIVE);
        account.setAccountType(AccountType.SAVINGS);

        accountRepository.saveAndFlush(account);

        // 3. Capture the latest reconciliation run ID.
        Long previousRunId = runRepository.findAll(
                        Sort.by(Sort.Direction.DESC, "id")
                ).stream()
                .map(Reconciliation::getId)
                .findFirst()
                .orElse(0L);

        // 4. Install a trigger that rejects only reconciliation audit inserts.
        jdbcTemplate.execute(
                "DROP TRIGGER IF EXISTS test_fail_reconciliation_audit_insert"
        );

        try {
            jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_reconciliation_audit_insert
                BEFORE INSERT ON audit_logs
                FOR EACH ROW
                BEGIN
                    IF NEW.action = 'RECONCILIATION_RUN' THEN
                        SIGNAL SQLSTATE '45000'
                        SET MESSAGE_TEXT = 'Injected reconciliation audit failure';
                    END IF;
                END
                """);

            // 5. Reconciliation should fail when its audit record is inserted.
            assertThrows(
                    RuntimeException.class,
                    () -> reconciliationService.reconcileTransfers()
            );

        } finally {
            // Always remove the trigger, even if an assertion fails.
            jdbcTemplate.execute(
                    "DROP TRIGGER IF EXISTS test_fail_reconciliation_audit_insert"
            );
        }

        // 6. Find the run created by this failed reconciliation.
        Reconciliation failedRun = runRepository.findAll(
                        Sort.by(Sort.Direction.DESC, "id")
                ).stream()
                .filter(run -> run.getId() > previousRunId)
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError("Failed reconciliation run was not persisted")
                );

        // 7. Verify failure status was committed independently.
        assertEquals(
                Reconciliation.RunStatus.FAILED,
                failedRun.getStatus()
        );

        assertNotNull(failedRun.getCompletedAt());

        // 8. Processing transaction should have rolled back its exceptions.
        List<ReconciliationException> exceptions =
                exceptionRepository.findByReconciliationRunId(failedRun.getId());

        assertTrue(
                exceptions.isEmpty(),
                "Reconciliation exceptions created during failed processing should roll back"
        );
    }


}
