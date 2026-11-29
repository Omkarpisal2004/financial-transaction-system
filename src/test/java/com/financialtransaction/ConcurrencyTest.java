package com.financialtransaction;

import com.financialtransaction.transfer.entity.Transfer;
import com.financialtransaction.transfer.entity.TransferStatus;
import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.entity.AccountStatus;
import com.financialtransaction.account.entity.AccountType;
import com.financialtransaction.account.entity.Currency;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.ledger.repository.LedgerEntryRepository;
import com.financialtransaction.security.userdetails.UserPrincipal;
import com.financialtransaction.transfer.dto.TransferRequest;
import com.financialtransaction.transfer.repository.TransferRepository;
import com.financialtransaction.transfer.service.TransferInitiationService;
import com.financialtransaction.transfer.service.TransferProcessingService;
import com.financialtransaction.transfer.service.TransferService;
import com.financialtransaction.user.entity.User;
import com.financialtransaction.user.entity.UserRole;
import com.financialtransaction.user.entity.UserStatus;
import com.financialtransaction.user.repository.UserRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class ConcurrencyTest {

    @Autowired
    private TransferService transferService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private TransferRepository transferRepository;

    @Autowired
    private TransferInitiationService transferInitiationService;

    @Autowired
    private TransferProcessingService transferProcessingService;



    @Test
    void concurrentTransfers_shouldPreventNegativeBalance()
            throws Exception {

        // 1. Create a dedicated test user.
        User user = new User();
        user.setName("Concurrency Test User");
        user.setEmail("concurrency-" + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        UserPrincipal principal = UserPrincipal.fromUser(user);

        // 2. Create source account with ₹10,000.
        Account source = new Account();
        source.setUser(user);
        source.setAccountNumber(generateAccountNumber());
        source.setBalance(new BigDecimal("10000.0000"));
        source.setCurrency(Currency.INR);
        source.setStatus(AccountStatus.ACTIVE);
        source.setAccountType(AccountType.SAVINGS);

        source = accountRepository.saveAndFlush(source);

        // 3. Create destination account with ₹0.
        Account destination = new Account();
        destination.setUser(user);
        destination.setAccountNumber(generateAccountNumber());
        destination.setBalance(BigDecimal.ZERO);
        destination.setCurrency(Currency.INR);
        destination.setStatus(AccountStatus.ACTIVE);
        destination.setAccountType(AccountType.SAVINGS);

        destination = accountRepository.saveAndFlush(destination);

        Long sourceId = source.getId();
        Long destinationId = destination.getId();

        long initialSourceLedgerCount =
                ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(
                        sourceId
                ).size();

        long initialDestinationLedgerCount =
                ledgerEntryRepository.findByAccountIdOrderByCreatedAtDesc(
                        destinationId
                ).size();

        // 4. Prepare two concurrent transfers.
        int numberOfThreads = 2;

        ExecutorService executor =
                Executors.newFixedThreadPool(numberOfThreads);

        CountDownLatch ready = new CountDownLatch(numberOfThreads);
        CountDownLatch start = new CountDownLatch(1);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger failureCount = new AtomicInteger();

        try {
            Future<?> transfer8000 = executor.submit(() -> {
                runTransfer(
                        principal,
                        sourceId,
                        destinationId,
                        new BigDecimal("8000"),
                        ready,
                        start,
                        successCount,
                        failureCount
                );
            });

            Future<?> transfer7000 = executor.submit(() -> {
                runTransfer(
                        principal,
                        sourceId,
                        destinationId,
                        new BigDecimal("7000"),
                        ready,
                        start,
                        successCount,
                        failureCount
                );
            });

            // Wait until both workers are ready.
            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Workers did not become ready in time"
            );

            // Release both workers together.
            start.countDown();

            // Future.get() propagates unexpected worker failures.
            transfer8000.get(30, TimeUnit.SECONDS);
            transfer7000.get(30, TimeUnit.SECONDS);

        } finally {
            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(10, TimeUnit.SECONDS),
                    "Executor did not terminate"
            );
        }

        // 5. Reload committed database state.
        Account finalSource =
                accountRepository.findById(sourceId).orElseThrow();

        Account finalDestination =
                accountRepository.findById(destinationId).orElseThrow();

        // 6. Verify the concurrency guarantees.
        assertEquals(
                1,
                successCount.get(),
                "Exactly one transfer should succeed"
        );

        assertEquals(
                1,
                failureCount.get(),
                "Exactly one transfer should fail"
        );

        assertTrue(
                finalSource.getBalance().compareTo(BigDecimal.ZERO) >= 0,
                "Source account balance must never be negative"
        );

        // ₹8,000 succeeds => ₹2,000 remains.
        // ₹7,000 succeeds => ₹3,000 remains.
        boolean validFinalBalance =
                finalSource.getBalance().compareTo(
                        new BigDecimal("2000")
                ) == 0
                        || finalSource.getBalance().compareTo(
                        new BigDecimal("3000")
                ) == 0;

        assertTrue(
                validFinalBalance,
                "Source balance should be ₹2,000 or ₹3,000, but was "
                        + finalSource.getBalance()
        );

        BigDecimal totalBalance =
                finalSource.getBalance().add(
                        finalDestination.getBalance()
                );

        assertEquals(
                0,
                totalBalance.compareTo(new BigDecimal("10000")),
                "Money must be conserved between the two accounts"
        );

        long finalSourceLedgerCount =
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(sourceId)
                        .size();

        long finalDestinationLedgerCount =
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(destinationId)
                        .size();

        assertEquals(
                initialSourceLedgerCount + 1,
                finalSourceLedgerCount,
                "One successful transfer should create one source ledger entry"
        );

        assertEquals(
                initialDestinationLedgerCount + 1,
                finalDestinationLedgerCount,
                "One successful transfer should create one destination ledger entry"
        );

        System.out.println("=== CONCURRENCY TEST RESULTS ===");
        System.out.println("Successful transfers: " + successCount.get());
        System.out.println("Failed transfers: " + failureCount.get());
        System.out.println("Final source balance: " + finalSource.getBalance());
        System.out.println(
                "Final destination balance: "
                        + finalDestination.getBalance()
        );
        System.out.println("Concurrency test passed.");
    }

    private void runTransfer(
            UserPrincipal principal,
            Long sourceId,
            Long destinationId,
            BigDecimal amount,
            CountDownLatch ready,
            CountDownLatch start,
            AtomicInteger successCount,
            AtomicInteger failureCount
    ) {
        var authentication =
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.getAuthorities()
                );

        var context =
                SecurityContextHolder.createEmptyContext();

        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);

        try {
            ready.countDown();

            if (!start.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Timed out waiting for concurrent start"
                );
            }

            // Every independent transfer gets its own idempotency key.
            String idempotencyKey = UUID.randomUUID().toString();

            transferService.createTransferIdempotent(
                    idempotencyKey,
                    new TransferRequest(
                            sourceId,
                            destinationId,
                            amount
                    )
            );

            successCount.incrementAndGet();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(
                    "Transfer worker interrupted", e
            );

        } catch (IllegalArgumentException | AccessDeniedException e) {
            failureCount.incrementAndGet();

            System.out.println(
                    "Expected transfer rejection for ₹"
                            + amount + ": " + e.getMessage()
            );

        } finally {
            SecurityContextHolder.clearContext();
        }
    }

//    private String generateAccountNumber() {
//        long number = 100_000_000_000L
//                + java.util.concurrent.ThreadLocalRandom.current()
//                .nextLong(900_000_000_000L);
//
//        return String.valueOf(number);
//    }

    @Test
    void sameTransferProcessedConcurrently_shouldExecuteOnlyOnce()
            throws Exception {

        // 1. Create test user.

        User user = new User();
        user.setName("Transfer Concurrency User");
        user.setEmail("transfer-concurrency-"
                + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        // 2. Create source account.

        Account source = new Account();
        source.setUser(user);
        source.setAccountNumber(generateAccountNumber());
        source.setBalance(new BigDecimal("10000.0000"));
        source.setCurrency(Currency.INR);
        source.setStatus(AccountStatus.ACTIVE);
        source.setAccountType(AccountType.SAVINGS);

        source = accountRepository.saveAndFlush(source);

        // 3. Create destination account.

        Account destination = new Account();
        destination.setUser(user);
        destination.setAccountNumber(generateAccountNumber());
        destination.setBalance(BigDecimal.ZERO);
        destination.setCurrency(Currency.INR);
        destination.setStatus(AccountStatus.ACTIVE);
        destination.setAccountType(AccountType.SAVINGS);

        destination = accountRepository.saveAndFlush(destination);

        Long sourceId = source.getId();
        Long destinationId = destination.getId();
        Long userId = user.getId();

        // 4. Create one PENDING transfer.

        BigDecimal amount = new BigDecimal("3000.00");

        TransferRequest request = new TransferRequest(
                sourceId,
                destinationId,
                amount
        );

        String transactionId = UUID.randomUUID().toString();

        transferInitiationService.createPendingTransfer(
                request,
                transactionId
        );

        // Verify initial state.

        Transfer pendingTransfer = transferRepository
                .findByTransactionId(transactionId)
                .orElseThrow();

        assertEquals(
                TransferStatus.PENDING,
                pendingTransfer.getStatus()
        );

        long initialSourceLedgerCount =
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(sourceId)
                        .size();

        long initialDestinationLedgerCount =
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(destinationId)
                        .size();

        // 5. Prepare two concurrent workers.

        int numberOfThreads = 2;

        ExecutorService executor =
                Executors.newFixedThreadPool(numberOfThreads);

        CountDownLatch ready = new CountDownLatch(numberOfThreads);
        CountDownLatch start = new CountDownLatch(1);

        try {

            Future<ProcessingResult> firstAttempt =
                    executor.submit(() ->
                            processConcurrently(
                                    transactionId,
                                    request,
                                    userId,
                                    ready,
                                    start
                            )
                    );

            Future<ProcessingResult> secondAttempt =
                    executor.submit(() ->
                            processConcurrently(
                                    transactionId,
                                    request,
                                    userId,
                                    ready,
                                    start
                            )
                    );

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Workers did not become ready"
            );

            // Release both workers simultaneously.

            start.countDown();

            ProcessingResult result1 =
                    firstAttempt.get(30, TimeUnit.SECONDS);

            ProcessingResult result2 =
                    secondAttempt.get(30, TimeUnit.SECONDS);

            // 6. Exactly one attempt must succeed.

            int successCount = 0;
            int rejectionCount = 0;

            if (result1.success()) {
                successCount++;
            } else {
                rejectionCount++;
            }

            if (result2.success()) {
                successCount++;
            } else {
                rejectionCount++;
            }

            assertEquals(
                    1,
                    successCount,
                    "Only one processing attempt should succeed"
            );

            assertEquals(
                    1,
                    rejectionCount,
                    "Second processing attempt should be rejected"
            );

            assertTrue(
                    result1.success()
                            || result1.failure() instanceof IllegalStateException
            );

            assertTrue(
                    result2.success()
                            || result2.failure() instanceof IllegalStateException
            );

        } finally {

            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(10, TimeUnit.SECONDS),
                    "Executor did not terminate"
            );
        }

        // 7. Verify committed database state.

        Account finalSource =
                accountRepository.findById(sourceId).orElseThrow();

        Account finalDestination =
                accountRepository.findById(destinationId).orElseThrow();

        Transfer finalTransfer =
                transferRepository.findByTransactionId(transactionId)
                        .orElseThrow();

        assertEquals(
                TransferStatus.SUCCESS,
                finalTransfer.getStatus()
        );

        assertEquals(
                0,
                finalSource.getBalance()
                        .compareTo(new BigDecimal("7000.0000"))
        );

        assertEquals(
                0,
                finalDestination.getBalance()
                        .compareTo(new BigDecimal("3000.0000"))
        );

        // Verify exactly one debit and one credit.

        assertEquals(
                initialSourceLedgerCount + 1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(sourceId)
                        .size()
        );

        assertEquals(
                initialDestinationLedgerCount + 1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(destinationId)
                        .size()
        );

        System.out.println(
                "Same transfer concurrency test passed."
        );
    }

    private ProcessingResult processConcurrently(
            String transactionId,
            TransferRequest request,
            Long userId,
            CountDownLatch ready,
            CountDownLatch start
    ) throws InterruptedException {

        ready.countDown();

        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException(
                    "Timed out waiting for concurrent start"
            );
        }

        try {

            transferProcessingService.processTransfer(
                    transactionId,
                    request,
                    userId
            );

            return new ProcessingResult(true, null);

        } catch (IllegalStateException exception) {

            return new ProcessingResult(false, exception);
        }
    }

    private String generateAccountNumber() {

        long number = 100_000_000_000L
                + ThreadLocalRandom.current()
                .nextLong(900_000_000_000L);

        return String.valueOf(number);
    }

    private record ProcessingResult(
            boolean success,
            RuntimeException failure
    ) {}
}