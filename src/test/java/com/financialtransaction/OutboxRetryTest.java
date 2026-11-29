package com.financialtransaction;

import com.financialtransaction.audit.entity.AuditAction;
import com.financialtransaction.audit.entity.AuditResult;
import com.financialtransaction.audit.repository.AuditLogRepository;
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

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class OutboxRetryTest {

    private static final String TRIGGER_NAME =
            "test_fail_outbox_audit_insert";

    @Autowired
    private OutboxProcessingService outboxProcessingService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long outboxEventId;

    @BeforeEach
    void setUp() {

        dropFailureTrigger();

        String uniqueId = UUID.randomUUID().toString();

        User user = new User();
        user.setName("Outbox Retry Test User");
        user.setEmail("outbox-retry-" + uniqueId + "@example.com");
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        OutboxEvent event = new OutboxEvent(
                user.getId(),
                AuditAction.TRANSFER_COMPLETED,
                UUID.randomUUID().toString(),
                AuditResult.SUCCESS,
                "Outbox retry integration test"
        );

        event = outboxEventRepository.saveAndFlush(event);

        outboxEventId = event.getId();

        createFailureTrigger();
    }

    @AfterEach
    void tearDown() {
        dropFailureTrigger();
    }

    @Test
    void failedAuditInsertShouldScheduleOutboxRetry() {

        long initialAuditCount = auditLogRepository.count();

        LocalDateTime beforeFailure = LocalDateTime.now();

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> outboxProcessingService.processEvent(outboxEventId)
        );

        assertNotNull(exception);

        outboxProcessingService.recordFailure(
                outboxEventId,
                exception.getMessage()
        );

        OutboxEvent updatedEvent = outboxEventRepository
                .findById(outboxEventId)
                .orElseThrow();

        assertEquals(
                OutboxStatus.PENDING,
                updatedEvent.getStatus(),
                "Event should remain PENDING for retry"
        );

        assertEquals(
                1,
                updatedEvent.getAttempts(),
                "Failed attempt count should increment"
        );

        assertNotNull(
                updatedEvent.getLastError(),
                "Failure reason should be recorded"
        );

        assertNotNull(updatedEvent.getLastAttemptAt());

        assertNotNull(updatedEvent.getNextAttemptAt());

        assertTrue(
                !updatedEvent.getNextAttemptAt().isBefore(
                        beforeFailure.plusMinutes(1)
                ),
                "Next retry should be scheduled at least one minute later"
        );

        assertEquals(
                initialAuditCount,
                auditLogRepository.count(),
                "Failed AuditLog insertion must not persist"
        );
    }

    private void createFailureTrigger() {

        jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_outbox_audit_insert
                BEFORE INSERT ON audit_logs
                FOR EACH ROW
                BEGIN
                    SIGNAL SQLSTATE '45000'
                    SET MESSAGE_TEXT = 'Injected outbox audit failure';
                END
                """);
    }

    private void dropFailureTrigger() {

        jdbcTemplate.execute(
                "DROP TRIGGER IF EXISTS " + TRIGGER_NAME
        );
    }

    @Test
    void outboxEventShouldBecomeFailedAfterMaximumAttempts() {

        for (int attempt = 1; attempt <= 5; attempt++) {

            outboxProcessingService.recordFailure(
                    outboxEventId,
                    "Injected failure attempt " + attempt
            );
        }

        OutboxEvent updatedEvent = outboxEventRepository
                .findById(outboxEventId)
                .orElseThrow();

        assertEquals(
                5,
                updatedEvent.getAttempts(),
                "Outbox event should stop after five failed attempts"
        );

        assertEquals(
                OutboxStatus.FAILED,
                updatedEvent.getStatus(),
                "Outbox event should become FAILED after maximum attempts"
        );

        assertEquals(
                "Injected failure attempt 5",
                updatedEvent.getLastError()
        );

        assertFalse(
                outboxProcessingService.processEvent(outboxEventId),
                "FAILED event must not be processed again"
        );
    }
}