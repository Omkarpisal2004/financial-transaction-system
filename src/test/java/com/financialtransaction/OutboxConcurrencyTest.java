package com.financialtransaction;

import com.financialtransaction.audit.entity.AuditAction;
import com.financialtransaction.audit.entity.AuditResult;
import com.financialtransaction.outbox.entity.OutboxEvent;
import com.financialtransaction.outbox.entity.OutboxStatus;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
import com.financialtransaction.outbox.service.OutboxProcessingService;
import com.financialtransaction.user.entity.User;
import com.financialtransaction.user.entity.UserRole;
import com.financialtransaction.user.entity.UserStatus;
import com.financialtransaction.user.repository.UserRepository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class OutboxConcurrencyTest {

    private static final String TRIGGER_NAME =
            "test_delay_outbox_audit_insert";

    @Autowired
    private OutboxProcessingService outboxProcessingService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long outboxEventId;
    private String transactionId;

    @BeforeEach
    void setUp() {

        dropDelayTrigger();

        String uniqueId = UUID.randomUUID().toString();

        User user = new User();
        user.setName("Outbox Concurrency Test User");
        user.setEmail("outbox-concurrency-" + uniqueId + "@example.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        transactionId = UUID.randomUUID().toString();

        OutboxEvent event = new OutboxEvent(
                user.getId(),
                AuditAction.TRANSFER_COMPLETED,
                transactionId,
                AuditResult.SUCCESS,
                "Concurrent processing integration test"
        );

        event = outboxEventRepository.saveAndFlush(event);

        outboxEventId = event.getId();

        createDelayTrigger();
    }

    @AfterEach
    void tearDown() {
        dropDelayTrigger();
    }

    @Test
    void shouldPreventDuplicateAuditWhenTwoWorkersProcessSameEvent()
            throws Exception {

        int initialAuditCount = getAuditCount();

        ExecutorService executor = Executors.newFixedThreadPool(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {

            Callable<Boolean> worker = () -> {

                ready.countDown();

                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException(
                            "Workers did not receive start signal"
                    );
                }

                return outboxProcessingService.processEvent(outboxEventId);
            };

            Future<Boolean> firstWorker = executor.submit(worker);
            Future<Boolean> secondWorker = executor.submit(worker);

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Both workers should be ready"
            );

            start.countDown();

            List<Boolean> results = List.of(
                    firstWorker.get(20, TimeUnit.SECONDS),
                    secondWorker.get(20, TimeUnit.SECONDS)
            );

            assertEquals(1, results.stream().filter(Boolean::booleanValue).count(),
                    "Exactly one worker should process the event");

            assertEquals(1, results.stream().filter(result -> !result).count(),
                    "The other worker should find the event already processed");

        } finally {

            start.countDown();

            executor.shutdown();

            assertTrue(
                    executor.awaitTermination(25, TimeUnit.SECONDS),
                    "Worker threads should terminate"
            );
        }

        OutboxEvent updatedEvent = outboxEventRepository
                .findById(outboxEventId)
                .orElseThrow();

        assertEquals(OutboxStatus.PROCESSED, updatedEvent.getStatus());

        assertEquals(
                initialAuditCount + 1,
                getAuditCount(),
                "Exactly one audit record should be created"
        );
    }

    private int getAuditCount() {

        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE transaction_id = ?",
                Integer.class,
                transactionId
        );
    }

    private void createDelayTrigger() {

        jdbcTemplate.execute("""
                CREATE TRIGGER test_delay_outbox_audit_insert
                BEFORE INSERT ON audit_logs
                FOR EACH ROW
                BEGIN
                    DO SLEEP(2);
                END
                """);
    }

    private void dropDelayTrigger() {

        jdbcTemplate.execute(
                "DROP TRIGGER IF EXISTS " + TRIGGER_NAME
        );
    }
}