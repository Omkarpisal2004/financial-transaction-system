package com.financialtransaction;

import com.financialtransaction.outbox.service.OutboxScheduler;
import com.financialtransaction.reconciliation.service.ReconciliationRecoveryScheduler;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
class FlywayContextSmokeTest {

    @Autowired
    private ApplicationContext applicationContext;

    @MockitoBean
    private OutboxScheduler outboxScheduler;

    @MockitoBean
    private ReconciliationRecoveryScheduler reconciliationRecoveryScheduler;

    @Test
    void applicationContextLoadsSuccessfully() {
        assertNotNull(applicationContext);
    }
}