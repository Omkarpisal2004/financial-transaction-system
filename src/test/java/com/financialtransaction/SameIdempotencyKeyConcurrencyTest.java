package com.financialtransaction;

import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.entity.AccountStatus;
import com.financialtransaction.account.entity.AccountType;
import com.financialtransaction.account.entity.Currency;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.idempotency.repository.IdempotencyRecordRepository;
import com.financialtransaction.ledger.repository.LedgerEntryRepository;
import com.financialtransaction.security.userdetails.UserPrincipal;
import com.financialtransaction.transfer.dto.TransferRequest;
import com.financialtransaction.transfer.dto.TransferResponse;
import com.financialtransaction.transfer.repository.TransferRepository;
import com.financialtransaction.transfer.service.TransferService;
import com.financialtransaction.user.entity.User;
import com.financialtransaction.user.entity.UserRole;
import com.financialtransaction.user.entity.UserStatus;
import com.financialtransaction.user.repository.UserRepository;
import com.financialtransaction.transfer.service.TransferProcessingService;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;


import com.financialtransaction.idempotency.entity.IdempotencyRecord;
import com.financialtransaction.idempotency.entity.IdempotencyStatus;

import com.financialtransaction.transfer.entity.Transfer;
import com.financialtransaction.transfer.entity.TransferStatus;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;


import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;


import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;



@SpringBootTest
@ActiveProfiles("test")
class SameIdempotencyKeyConcurrencyTest {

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
    private IdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoSpyBean
    private TransferProcessingService transferProcessingService;
    @Test
    void concurrentRequestsWithSameIdempotencyKey_shouldExecuteTransferOnlyOnce()
            throws Exception {

        // 1. Create dedicated test user.
        User user = new User();
        user.setName("Same Idempotency Test User");
        user.setEmail("same-idempotency-" + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        UserPrincipal principal = UserPrincipal.fromUser(user);

        // 2. Create source account with ₹10,000.
        Account source = new Account();
        source.setUser(user);
        source.setAccountNumber(generateAccountNumber());
        source.setBalance(new BigDecimal("10000.00"));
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

        // 4. All workers use exactly the same request and key.
        String idempotencyKey = UUID.randomUUID().toString();

        TransferRequest request = new TransferRequest(
                sourceId,
                destinationId,
                new BigDecimal("1000.00")
        );

        int numberOfThreads = 10;

        // 5. Coordinate concurrent processing.
        CountDownLatch processingEntered = new CountDownLatch(1);
        CountDownLatch releaseProcessing = new CountDownLatch(1);

        // Only the other 9 workers must finish before releasing
        // the first paused processing invocation.
        CountDownLatch workersFinished =
                new CountDownLatch(numberOfThreads - 1);

        AtomicInteger processingCalls = new AtomicInteger(0);

        AtomicReference<Thread> processingThread =
                new AtomicReference<>();

        // Pause ONLY the first invocation.
        // All subsequent invocations execute normally.
        doAnswer(invocation -> {

            int callNumber = processingCalls.incrementAndGet();

            if (callNumber == 1) {

                processingThread.set(Thread.currentThread());

                processingEntered.countDown();

                if (!releaseProcessing.await(20, TimeUnit.SECONDS)) {
                    throw new IllegalStateException(
                            "Timed out waiting to release transfer processing"
                    );
                }
            }

            return invocation.callRealMethod();

        }).when(transferProcessingService).processTransfer(
                anyString(),
                any(TransferRequest.class),
                anyLong()
        );

        ExecutorService executor =
                Executors.newFixedThreadPool(numberOfThreads);

        CountDownLatch ready = new CountDownLatch(numberOfThreads);
        CountDownLatch start = new CountDownLatch(1);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger inProgressCount = new AtomicInteger();

        Set<String> transactionIds = ConcurrentHashMap.newKeySet();

        List<Future<WorkerResult>> futures = new ArrayList<>();
        List<Throwable> failures = new ArrayList<>();

        try {

            // 6. Submit 10 concurrent workers.
            for (int i = 0; i < numberOfThreads; i++) {

                futures.add(executor.submit(() -> {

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

                        try {

                            TransferResponse response =
                                    transferService.createTransferIdempotent(
                                            idempotencyKey,
                                            request
                                    );

                            return new WorkerResult(
                                    WorkerStatus.SUCCESS,
                                    Optional.of(response)
                            );

                        } catch (IllegalStateException exception) {

                            String message = exception.getMessage();

                            if (message != null && message.startsWith(
                                    "Request with this idempotency key is already being processed:"
                            )) {

                                return new WorkerResult(
                                        WorkerStatus.IN_PROGRESS,
                                        Optional.empty()
                                );
                            }

                            throw exception;
                        }

                    } finally {

                        // The first paused processing thread must not
                        // count itself as a completed worker.
                        if (Thread.currentThread() != processingThread.get()) {
                            workersFinished.countDown();
                        }

                        SecurityContextHolder.clearContext();
                    }
                }));
            }

            // 7. Wait until all workers are ready.
            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Workers did not become ready in time"
            );

            // Release all workers together.
            start.countDown();

            // Ensure the first processing invocation is paused.
            assertTrue(
                    processingEntered.await(10, TimeUnit.SECONDS),
                    "No request entered transfer processing"
            );

            // Let the other 9 workers finish while the first
            // processing invocation remains paused.
            assertTrue(
                    workersFinished.await(30, TimeUnit.SECONDS),
                    "Other 9 workers did not finish while first processing was paused"
            );

        } finally {

            // Always release the paused invocation, even if
            // an assertion or another operation fails.
            releaseProcessing.countDown();
        }

        try {

            // 8. Collect every worker result.
            for (int i = 0; i < futures.size(); i++) {

                try {

                    WorkerResult result =
                            futures.get(i).get(60, TimeUnit.SECONDS);

                    if (result.status() == WorkerStatus.SUCCESS) {

                        successCount.incrementAndGet();

                        result.response().ifPresent(response ->
                                transactionIds.add(response.transactionId())
                        );

                    } else if (result.status() == WorkerStatus.IN_PROGRESS) {

                        inProgressCount.incrementAndGet();
                    }

                    System.out.println(
                            "Worker " + i + " result: " + result.status()
                    );

                } catch (Exception exception) {

                    failures.add(exception);

                    System.out.println(
                            "Worker " + i + " failed: " + exception
                    );
                }
            }

        } finally {

            executor.shutdown();

            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {

                executor.shutdownNow();

                assertTrue(
                        executor.awaitTermination(10, TimeUnit.SECONDS),
                        "Executor did not terminate"
                );
            }
        }

        // 9. Report worker failures after collecting all results.
        if (!failures.isEmpty()) {

            AssertionError error = new AssertionError(
                    failures.size() + " worker(s) failed"
            );

            failures.forEach(error::addSuppressed);

            throw error;
        }

        // 10. Verify all 10 requests were handled.
        assertEquals(
                numberOfThreads,
                successCount.get() + inProgressCount.get(),
                "Every request should either succeed or encounter IN_PROGRESS"
        );

        assertTrue(
                successCount.get() >= 1,
                "At least one request should return a successful response"
        );

        // Every successful response must reference the same transfer.
        assertEquals(
                1,
                transactionIds.size(),
                "All successful responses must have the same transaction ID"
        );

        // 11. Reload committed database state.
        Account finalSource =
                accountRepository.findById(sourceId).orElseThrow();

        Account finalDestination =
                accountRepository.findById(destinationId).orElseThrow();

        // 12. Verify financial operation executed exactly once.
        assertEquals(
                0,
                finalSource.getBalance().compareTo(
                        new BigDecimal("9000.00")
                ),
                "Source balance should be ₹9,000"
        );

        assertEquals(
                0,
                finalDestination.getBalance().compareTo(
                        new BigDecimal("1000.00")
                ),
                "Destination balance should be ₹1,000"
        );

        // 13. Verify exactly one debit and one credit ledger entry.
        assertEquals(
                1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(sourceId)
                        .size(),
                "Exactly one debit entry should exist"
        );

        assertEquals(
                1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(destinationId)
                        .size(),
                "Exactly one credit entry should exist"
        );

        // 14. Verify idempotency record.
        var idempotencyRecord =
                idempotencyRecordRepository
                        .findByIdempotencyKey(idempotencyKey)
                        .orElseThrow();

        assertEquals(
                "COMPLETED",
                idempotencyRecord.getStatus().name(),
                "Idempotency record should be COMPLETED"
        );

        assertNotNull(
                idempotencyRecord.getResponseBody(),
                "Cached response should not be null"
        );

        // 15. Verify cached response points to the persisted transfer.
        TransferResponse cachedResponse =
                objectMapper.readValue(
                        idempotencyRecord.getResponseBody(),
                        TransferResponse.class
                );

        assertNotNull(cachedResponse.transactionId());

        assertEquals(
                cachedResponse.transactionId(),
                transactionIds.iterator().next(),
                "Cached response and successful responses should share transaction ID"
        );

        assertTrue(
                transferRepository
                        .findByTransactionId(cachedResponse.transactionId())
                        .isPresent(),
                "The transfer should exist in the database"
        );

        System.out.println("=== SAME IDEMPOTENCY KEY TEST ===");
        System.out.println("Total requests: " + numberOfThreads);
        System.out.println("Successful responses: " + successCount.get());
        System.out.println("IN_PROGRESS rejections: " + inProgressCount.get());
        System.out.println("Processing method calls: " + processingCalls.get());
        System.out.println("Final source balance: " + finalSource.getBalance());
        System.out.println("Final destination balance: " + finalDestination.getBalance());
        System.out.println("Transaction ID: " + cachedResponse.transactionId());
        System.out.println("Same idempotency key test passed.");
    }

    private String generateAccountNumber() {

        long number = 100_000_000_000L
                + java.util.concurrent.ThreadLocalRandom.current()
                .nextLong(900_000_000_000L);

        return String.valueOf(number);
    }

    private enum WorkerStatus {
        SUCCESS,
        IN_PROGRESS
    }

    private record WorkerResult(
            WorkerStatus status,
            Optional<TransferResponse> response
    ) {}

    @Test
    void retryAfterSuccessfulTransferButIncompleteIdempotency_shouldRecoverResponse()
            throws Exception {

        // 1. Create a new test user
        User user = new User();
        user.setName("Recovery Test User");
        user.setEmail("recovery-" + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password");

        user = userRepository.saveAndFlush(user);

        // 2. Create source account
        Account source = new Account();
        source.setUser(user);
        source.setAccountNumber(
                "SRC" + UUID.randomUUID().toString().replace("-", "").substring(0, 10)
        );
        source.setBalance(new BigDecimal("9000.0000"));
        source.setCurrency(Currency.INR);
        source.setStatus(AccountStatus.ACTIVE);
        source.setAccountType(AccountType.SAVINGS);

        source = accountRepository.saveAndFlush(source);

        // 3. Create destination account
        Account destination = new Account();
        destination.setUser(user);
        destination.setAccountNumber(
                "DST" + UUID.randomUUID().toString().replace("-", "").substring(0, 10)
        );
        destination.setBalance(new BigDecimal("1000.0000"));
        destination.setCurrency(Currency.INR);
        destination.setStatus(AccountStatus.ACTIVE);
        destination.setAccountType(AccountType.SAVINGS);

        destination = accountRepository.saveAndFlush(destination);

        // 4. Create original transfer request
        TransferRequest request = new TransferRequest(
                source.getId(),
                destination.getId(),
                new BigDecimal("1000.00")
        );

        String idempotencyKey = UUID.randomUUID().toString();
        String transactionId = UUID.randomUUID().toString();

        // 5. Calculate the same request hash used by TransferService
        String requestJson = objectMapper.writeValueAsString(request);

        byte[] hashBytes = MessageDigest.getInstance("SHA-256")
                .digest(requestJson.getBytes(StandardCharsets.UTF_8));

        String requestHash = HexFormat.of().formatHex(hashBytes);

        // 6. Simulate an already successful financial transfer
        Transfer transfer = new Transfer();
        transfer.setTransactionId(transactionId);
        transfer.setFromAccount(source);
        transfer.setToAccount(destination);
        transfer.setAmount(new BigDecimal("1000.00"));
        transfer.setStatus(TransferStatus.SUCCESS);

        transferRepository.saveAndFlush(transfer);

        // 7. Simulate incomplete idempotency bookkeeping
        IdempotencyRecord record = new IdempotencyRecord();
        record.setIdempotencyKey(idempotencyKey);
        record.setRequestHash(requestHash);
        record.setTransactionId(transactionId);
        record.setStatus(IdempotencyStatus.IN_PROGRESS);
        record.setUser(user);

        idempotencyRecordRepository.saveAndFlush(record);

        // 8. Capture balances and ledger count before retry
        BigDecimal sourceBalanceBefore = accountRepository
                .findById(source.getId())
                .orElseThrow()
                .getBalance();

        BigDecimal destinationBalanceBefore = accountRepository
                .findById(destination.getId())
                .orElseThrow()
                .getBalance();

        long ledgerCountBefore = ledgerEntryRepository.count();

        // 9. Set authenticated user
        UserPrincipal principal = UserPrincipal.fromUser(user);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.getAuthorities()
                )
        );

        try {

            // 10. Retry the same request
            TransferResponse response = transferService.createTransferIdempotent(
                    idempotencyKey,
                    request
            );

            // 11. Verify recovered response
            assertNotNull(response);
            assertEquals(transactionId, response.transactionId());
            assertEquals("SUCCESS", response.status());

        } finally {
            SecurityContextHolder.clearContext();
        }

        // 12. Verify idempotency record is COMPLETED
        IdempotencyRecord updatedRecord = idempotencyRecordRepository
                .findByIdempotencyKey(idempotencyKey)
                .orElseThrow();

        assertEquals(IdempotencyStatus.COMPLETED, updatedRecord.getStatus());
        assertNotNull(updatedRecord.getResponseBody());
        assertNotNull(updatedRecord.getUser());
        assertEquals(user.getId(), updatedRecord.getUser().getId());

        // 13. Verify no duplicate financial processing
        BigDecimal sourceBalanceAfter = accountRepository
                .findById(source.getId())
                .orElseThrow()
                .getBalance();

        BigDecimal destinationBalanceAfter = accountRepository
                .findById(destination.getId())
                .orElseThrow()
                .getBalance();

        assertEquals(0, sourceBalanceBefore.compareTo(sourceBalanceAfter));
        assertEquals(0, destinationBalanceBefore.compareTo(destinationBalanceAfter));

        assertEquals(ledgerCountBefore, ledgerEntryRepository.count());

        // 14. Verify only the original transfer exists
        assertEquals(
                transactionId,
                transferRepository.findByTransactionId(transactionId)
                        .orElseThrow()
                        .getTransactionId()
        );
    }
    @Test
    void retryWhenTransferDoesNotExist_shouldCreateAndProcessTransfer()
            throws Exception {

        // 1. Create test user.
        User user = new User();
        user.setName("Missing Transfer Recovery User");
        user.setEmail("missing-transfer-" + UUID.randomUUID() + "@test.com");
        user.setPasswordHash("test-password");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        // 2. Create source account.
        Account source = new Account();
        source.setUser(user);
        source.setAccountNumber(generateAccountNumber());
        source.setBalance(new BigDecimal("5000.00"));
        source.setCurrency(Currency.INR);
        source.setStatus(AccountStatus.ACTIVE);
        source.setAccountType(AccountType.SAVINGS);

        source = accountRepository.saveAndFlush(source);

        // 3. Create destination account.
        Account destination = new Account();
        destination.setUser(user);
        destination.setAccountNumber(generateAccountNumber());
        destination.setBalance(new BigDecimal("1000.00"));
        destination.setCurrency(Currency.INR);
        destination.setStatus(AccountStatus.ACTIVE);
        destination.setAccountType(AccountType.SAVINGS);

        destination = accountRepository.saveAndFlush(destination);

        // 4. Create transfer request.
        TransferRequest request = new TransferRequest(
                source.getId(),
                destination.getId(),
                new BigDecimal("750.00")
        );

        String idempotencyKey = UUID.randomUUID().toString();
        String transactionId = UUID.randomUUID().toString();

        // 5. Calculate request hash.
        String requestJson = objectMapper.writeValueAsString(request);

        byte[] hashBytes = MessageDigest.getInstance("SHA-256")
                .digest(requestJson.getBytes(StandardCharsets.UTF_8));

        String requestHash = HexFormat.of().formatHex(hashBytes);

        // 6. Create IN_PROGRESS idempotency record.
        // IMPORTANT: No Transfer entity is created.
        IdempotencyRecord record = new IdempotencyRecord();

        record.setIdempotencyKey(idempotencyKey);
        record.setRequestHash(requestHash);
        record.setTransactionId(transactionId);
        record.setStatus(IdempotencyStatus.IN_PROGRESS);
        record.setUser(user);

        idempotencyRecordRepository.saveAndFlush(record);

        // 7. Verify initial state.
        assertTrue(
                transferRepository.findByTransactionId(transactionId).isEmpty(),
                "Transfer must not exist before recovery"
        );

        // 8. Authenticate user.
        UserPrincipal principal = UserPrincipal.fromUser(user);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.getAuthorities()
                )
        );

        try {

            // 9. Retry the original request.
            TransferResponse response =
                    transferService.createTransferIdempotent(
                            idempotencyKey,
                            request
                    );

            // 10. Verify successful response.
            assertNotNull(response);
            assertEquals(transactionId, response.transactionId());
            assertEquals("SUCCESS", response.status());

        } finally {
            SecurityContextHolder.clearContext();
        }

        // 11. Verify Transfer was created and processed.
        Transfer recoveredTransfer = transferRepository
                .findByTransactionId(transactionId)
                .orElseThrow();

        assertEquals(TransferStatus.SUCCESS, recoveredTransfer.getStatus());

        // 12. Verify account balances.
        Account updatedSource = accountRepository
                .findById(source.getId())
                .orElseThrow();

        Account updatedDestination = accountRepository
                .findById(destination.getId())
                .orElseThrow();

        assertEquals(
                0,
                updatedSource.getBalance().compareTo(new BigDecimal("4250.00"))
        );

        assertEquals(
                0,
                updatedDestination.getBalance().compareTo(new BigDecimal("1750.00"))
        );

        // 13. Verify double-entry ledger.
        assertEquals(
                1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(source.getId())
                        .size(),
                "Exactly one DEBIT entry should exist"
        );

        assertEquals(
                1,
                ledgerEntryRepository
                        .findByAccountIdOrderByCreatedAtDesc(destination.getId())
                        .size(),
                "Exactly one CREDIT entry should exist"
        );

        // 14. Verify idempotency completion.
        IdempotencyRecord updatedRecord = idempotencyRecordRepository
                .findByIdempotencyKey(idempotencyKey)
                .orElseThrow();

        assertEquals(IdempotencyStatus.COMPLETED, updatedRecord.getStatus());
        assertNotNull(updatedRecord.getResponseBody());
        assertNotNull(updatedRecord.getUser());
        assertEquals(user.getId(), updatedRecord.getUser().getId());

        System.out.println("Missing transfer recovery test passed.");
    }
}