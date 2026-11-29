package com.financialtransaction.transfer.service;

import com.financialtransaction.audit.entity.AuditAction;
import com.financialtransaction.audit.entity.AuditResult;
import org.mockito.ArgumentCaptor;
import com.financialtransaction.audit.service.AuditService;
import com.financialtransaction.idempotency.service.IdempotencyService;
import com.financialtransaction.security.userdetails.UserPrincipal;
import com.financialtransaction.transfer.dto.TransferRequest;
import com.financialtransaction.transfer.dto.TransferResponse;
import com.financialtransaction.transfer.repository.TransferRepository;
import com.financialtransaction.account.entity.Account;
import com.financialtransaction.idempotency.entity.IdempotencyRecord;
import com.financialtransaction.idempotency.entity.IdempotencyStatus;
import com.financialtransaction.transfer.entity.Transfer;
import com.financialtransaction.transfer.entity.TransferStatus;
import org.springframework.test.util.ReflectionTestUtils;
import com.financialtransaction.user.entity.User;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    @Mock
    private TransferRepository transferRepository;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private TransferInitiationService transferInitiationService;

    @Mock
    private TransferProcessingService transferProcessingService;

    @Mock
    private TransferFailureService transferFailureService;

    @Mock
    private AuditService auditService;

    @Mock
    private UserPrincipal principal;

    private TransferService transferService;

    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setup() {

        meterRegistry = new SimpleMeterRegistry();

        transferService = new TransferService(
                transferRepository,
                idempotencyService,
                transferInitiationService,
                transferProcessingService,
                transferFailureService,
                new ObjectMapper(),
                auditService,
                meterRegistry
        );

        when(principal.getId()).thenReturn(1L);

        UsernamePasswordAuthenticationToken authToken =
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        Collections.emptyList()
                );

        SecurityContextHolder.getContext()
                .setAuthentication(authToken);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void shouldMarkTransferAndIdempotencyFailed_whenProcessingFails() {

        String idempotencyKey = "test-key-456";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("500.00")
        );

        RuntimeException exception =
                new IllegalArgumentException("Insufficient balance");

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.empty());

        when(transferInitiationService.createPendingTransfer(
                eq(request),
                anyString()
        )).thenAnswer(invocation -> invocation.getArgument(1));

        when(transferProcessingService.processTransfer(
                anyString(),
                eq(request),
                eq(1L)
        )).thenThrow(exception);

        RuntimeException actualException = assertThrows(
                RuntimeException.class,
                () -> transferService.createTransferIdempotent(
                        idempotencyKey,
                        request
                )
        );
        ArgumentCaptor<String> transactionIdCaptor =
                ArgumentCaptor.forClass(String.class);

        verify(transferInitiationService).createPendingTransfer(
                eq(request),
                transactionIdCaptor.capture()
        );

        String transactionId = transactionIdCaptor.getValue();

        assertEquals(
                "Insufficient balance",
                actualException.getMessage()
        );


        verify(transferProcessingService).processTransfer(
                transactionId,
                request,
                1L
        );

        verify(idempotencyService).markFailed(idempotencyKey, 1L);

        verify(auditService).log(
                1L,
                AuditAction.TRANSFER_FAILED,
                transactionId,
                AuditResult.FAILURE,
                "Insufficient balance"
        );

        verify(idempotencyService, never())
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());
    }
    @Test
    void shouldNotMarkTransferFailed_whenIdempotencyCompletionFails() {

        String idempotencyKey = "test-key-789";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("1000.00")
        );

        TransferResponse expectedResponse = new TransferResponse(
                "txn-789",
                1L,
                2L,
                new BigDecimal("1000.00"),
                "SUCCESS"
        );

        // No existing idempotency record
        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.empty());

        // Create PENDING transfer
        when(transferInitiationService.createPendingTransfer(
                eq(request),
                anyString()
        )).thenAnswer(invocation -> invocation.getArgument(1));

        // Financial processing succeeds
        when(transferProcessingService.processTransfer(
                anyString(),
                eq(request),
                eq(1L)
        )).thenReturn(expectedResponse);

        // Idempotency completion fails
        doThrow(new RuntimeException("Database unavailable"))
                .when(idempotencyService)
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());

        // Execute service method
        TransferResponse actualResponse =
                transferService.createTransferIdempotent(
                        idempotencyKey,
                        request
                );

        // Response should still indicate SUCCESS
        assertNotNull(actualResponse);
        assertEquals("SUCCESS", actualResponse.status());
        assertEquals("txn-789", actualResponse.transactionId());

        // Financial processing should execute exactly once
        verify(transferProcessingService, times(1))
                .processTransfer(anyString(), eq(request), eq(1L));

        // Completion should be attempted
        verify(idempotencyService, times(1))
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());

        // Successful transfer must never be marked FAILED
        verify(transferFailureService, never())
                .markFailed(anyString(), anyString());

        verify(idempotencyService, never())
                .markFailed(idempotencyKey, 1L);

        // No failure audit should be generated
        verifyNoInteractions(auditService);
    }

    @Test
    void shouldRecoverSuccessfulTransfer_whenIdempotencyRecordIsInProgress() {

        String idempotencyKey = "test-recovery-key";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        String requestHash = ReflectionTestUtils.invokeMethod(
                transferService,
                "calculateRequestHash",
                request
        );

        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        // Existing record ka owner current user (ID: 1) hai
        User existingUser = mock(User.class);
        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(existingRecord.getRequestHash()).thenReturn(requestHash);
        when(existingRecord.getStatus()).thenReturn(IdempotencyStatus.IN_PROGRESS);
        when(existingRecord.getTransactionId()).thenReturn("TXN-RECOVERY-001");

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        Transfer existingTransfer = mock(Transfer.class);
        Account fromAccount = mock(Account.class);
        Account toAccount = mock(Account.class);

        when(existingTransfer.getTransactionId()).thenReturn("TXN-RECOVERY-001");
        when(existingTransfer.getStatus()).thenReturn(TransferStatus.SUCCESS);

        when(existingTransfer.getFromAccount()).thenReturn(fromAccount);
        when(existingTransfer.getToAccount()).thenReturn(toAccount);

        when(fromAccount.getId()).thenReturn(1L);
        when(toAccount.getId()).thenReturn(2L);

        when(existingTransfer.getAmount()).thenReturn(new BigDecimal("100.00"));

        when(transferRepository.findByTransactionId("TXN-RECOVERY-001"))
                .thenReturn(Optional.of(existingTransfer));

        TransferResponse response = transferService.createTransferIdempotent(
                idempotencyKey,
                request
        );

        assertNotNull(response);
        assertEquals("TXN-RECOVERY-001", response.transactionId());
        assertEquals("SUCCESS", response.status());

        verify(transferProcessingService, never())
                .processTransfer(anyString(), any(), anyLong());

        verify(transferInitiationService, never())
                .createPendingTransfer(any(), anyString());

        verify(idempotencyService, times(1))
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());
    }

    @Test
    void shouldMarkIdempotencyFailed_whenExistingTransferIsFailed() {

        String idempotencyKey = "test-failed-recovery-key";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        String requestHash = ReflectionTestUtils.invokeMethod(
                transferService,
                "calculateRequestHash",
                request
        );

        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        // Existing record ka owner current user (ID: 1) hai
        User existingUser = mock(User.class);
        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(existingRecord.getRequestHash()).thenReturn(requestHash);
        when(existingRecord.getStatus()).thenReturn(IdempotencyStatus.IN_PROGRESS);
        when(existingRecord.getTransactionId()).thenReturn("TXN-FAILED-001");

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        Transfer existingTransfer = mock(Transfer.class);

        when(existingTransfer.getStatus()).thenReturn(TransferStatus.FAILED);

        when(transferRepository.findByTransactionId("TXN-FAILED-001"))
                .thenReturn(Optional.of(existingTransfer));

        assertThrows(
                IllegalStateException.class,
                () -> transferService.createTransferIdempotent(
                        idempotencyKey,
                        request
                )
        );

        verify(idempotencyService, times(1))
                .markFailed(idempotencyKey, 1L);

        verify(transferProcessingService, never())
                .processTransfer(anyString(), any(), anyLong());

        verify(transferInitiationService, never())
                .createPendingTransfer(any(), anyString());

        verify(idempotencyService, never())
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());
    }
    @Test
    void shouldRejectIdempotencyKey_whenUsedByDifferentUser() {

        String idempotencyKey = "user-a-private-key";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        // User A owns the existing idempotency record.
        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        User existingUser = mock(User.class);

        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        // Change authenticated user from User A (ID 1) to User B (ID 2).
        when(principal.getId()).thenReturn(2L);

        // User B attempts to reuse User A's key.
        assertThrows(
                AccessDeniedException.class,
                () -> transferService.createTransferIdempotent(
                        idempotencyKey,
                        request
                )
        );

        // User B must not receive or process User A's transfer.
        verify(idempotencyService, times(1))
                .findByKey(idempotencyKey);

        verify(transferProcessingService, never())
                .processTransfer(anyString(), any(), anyLong());

        verify(transferInitiationService, never())
                .createPendingTransfer(any(), anyString());

        verify(transferFailureService, never())
                .markFailed(anyString(), anyString());

        verify(idempotencyService, never())
                .markCompleted(anyString(), anyLong(), anyString());

        verify(idempotencyService, never())
                .markFailed(anyString(), anyLong());

        verifyNoInteractions(auditService);
    }

    @Test
    void shouldProcessPendingTransfer_whenIdempotencyRecordIsInProgress() {

        String idempotencyKey = "test-pending-recovery-key";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        String requestHash = ReflectionTestUtils.invokeMethod(
                transferService,
                "calculateRequestHash",
                request
        );

        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        User existingUser = mock(User.class);
        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(existingRecord.getRequestHash()).thenReturn(requestHash);
        when(existingRecord.getStatus()).thenReturn(IdempotencyStatus.IN_PROGRESS);
        when(existingRecord.getTransactionId()).thenReturn("TXN-PENDING-001");

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        Transfer existingTransfer = mock(Transfer.class);

        when(existingTransfer.getStatus()).thenReturn(TransferStatus.PENDING);

        when(transferRepository.findByTransactionId("TXN-PENDING-001"))
                .thenReturn(Optional.of(existingTransfer));

        TransferResponse expectedResponse = mock(TransferResponse.class);

        when(transferProcessingService.processTransfer(
                "TXN-PENDING-001",
                request,
                1L
        )).thenReturn(expectedResponse);

        assertEquals(
                0.0,
                meterRegistry.counter("transfers.success").count()
        );

        TransferResponse response = transferService.createTransferIdempotent(
                idempotencyKey,
                request
        );

        assertNotNull(response);

        assertEquals(
                1.0,
                meterRegistry.counter("transfers.success").count()
        );

        verify(transferProcessingService, times(1))
                .processTransfer("TXN-PENDING-001", request, 1L);

        verify(idempotencyService, times(1))
                .markCompleted(eq(idempotencyKey), eq(1L), anyString());
    }
    @Test
    void shouldRejectIdempotencyKey_whenReusedWithDifferentPayload() {

        String idempotencyKey = "test-payload-mismatch-key";

        TransferRequest originalRequest = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        TransferRequest differentRequest = new TransferRequest(
                1L,
                2L,
                new BigDecimal("500.00")
        );

        String originalRequestHash = ReflectionTestUtils.invokeMethod(
                transferService,
                "calculateRequestHash",
                originalRequest
        );

        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        User existingUser = mock(User.class);

        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(existingRecord.getRequestHash()).thenReturn(originalRequestHash);

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> transferService.createTransferIdempotent(
                        idempotencyKey,
                        differentRequest
                )
        );

        assertEquals(
                "Idempotency key already used with a different request payload",
                exception.getMessage()
        );

        verify(idempotencyService, times(1))
                .findByKey(idempotencyKey);

        verify(transferInitiationService, never())
                .createPendingTransfer(any(), anyString());

        verify(transferProcessingService, never())
                .processTransfer(anyString(), any(), anyLong());

        verify(idempotencyService, never())
                .markCompleted(anyString(), anyLong(), anyString());

        verify(idempotencyService, never())
                .markFailed(anyString(), anyLong());

        verifyNoInteractions(auditService);
    }
    @Test
    void shouldRejectRequest_whenExistingIdempotencyRecordIsFailed() {

        String idempotencyKey = "test-failed-idempotency-key";

        TransferRequest request = new TransferRequest(
                1L,
                2L,
                new BigDecimal("100.00")
        );

        String requestHash = ReflectionTestUtils.invokeMethod(
                transferService,
                "calculateRequestHash",
                request
        );

        IdempotencyRecord existingRecord = mock(IdempotencyRecord.class);

        User existingUser = mock(User.class);

        when(existingRecord.getUser()).thenReturn(existingUser);
        when(existingUser.getId()).thenReturn(1L);

        when(existingRecord.getRequestHash()).thenReturn(requestHash);
        when(existingRecord.getStatus()).thenReturn(IdempotencyStatus.FAILED);

        when(idempotencyService.findByKey(idempotencyKey))
                .thenReturn(Optional.of(existingRecord));

        IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                () -> transferService.createTransferIdempotent(
                        idempotencyKey,
                        request
                )
        );

        assertEquals(
                "Previous request with this idempotency key failed: " + idempotencyKey,
                exception.getMessage()
        );

        verify(transferInitiationService, never())
                .createPendingTransfer(any(), anyString());

        verify(transferProcessingService, never())
                .processTransfer(anyString(), any(), anyLong());

        verify(idempotencyService, never())
                .markCompleted(anyString(), anyLong(), anyString());

        verify(idempotencyService, never())
                .markFailed(anyString(), anyLong());

        verifyNoInteractions(auditService);
    }
}
