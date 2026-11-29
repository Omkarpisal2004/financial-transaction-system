package com.financialtransaction;

import com.financialtransaction.outbox.entity.OutboxEvent;
import com.financialtransaction.outbox.entity.OutboxStatus;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
import com.financialtransaction.outbox.service.OutboxProcessingService;
import com.financialtransaction.outbox.service.OutboxScheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxSchedulerTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private OutboxProcessingService outboxProcessingService;

    @InjectMocks
    private OutboxScheduler outboxScheduler;

    @Test
    void shouldContinueProcessingNextEvents_whenOneEventFails() {

        // Arrange
        OutboxEvent firstEvent = mock(OutboxEvent.class);
        OutboxEvent secondEvent = mock(OutboxEvent.class);

        when(firstEvent.getId()).thenReturn(1L);
        when(secondEvent.getId()).thenReturn(2L);

        when(outboxEventRepository
                .findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
                        eq(OutboxStatus.PENDING),
                        any()
                ))
                .thenReturn(List.of(firstEvent, secondEvent));

        doThrow(new RuntimeException("Injected processing failure"))
                .when(outboxProcessingService)
                .processEvent(1L);

        // Act
        outboxScheduler.processPendingEvents();

        // Assert
        verify(outboxProcessingService).processEvent(1L);

        verify(outboxProcessingService).recordFailure(
                1L,
                "Injected processing failure"
        );

        verify(outboxProcessingService).processEvent(2L);

        verify(outboxProcessingService, never())
                .recordFailure(eq(2L), any());
    }

    @Test
    void shouldContinueProcessingNextEvents_whenFailureRecordingAlsoFails() {

        // Arrange
        OutboxEvent firstEvent = mock(OutboxEvent.class);
        OutboxEvent secondEvent = mock(OutboxEvent.class);

        when(firstEvent.getId()).thenReturn(1L);
        when(secondEvent.getId()).thenReturn(2L);

        when(outboxEventRepository
                .findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByCreatedAtAsc(
                        eq(OutboxStatus.PENDING),
                        any()
                ))
                .thenReturn(List.of(firstEvent, secondEvent));

        // First event processing fails.
        doThrow(new RuntimeException("Injected processing failure"))
                .when(outboxProcessingService)
                .processEvent(1L);

        // Recording that failure also fails.
        doThrow(new RuntimeException("Injected failure recording exception"))
                .when(outboxProcessingService)
                .recordFailure(
                        1L,
                        "Injected processing failure"
                );

        // Act
        outboxScheduler.processPendingEvents();

        // Assert

        // First event processing was attempted.
        verify(outboxProcessingService).processEvent(1L);

        // Failure recording was attempted.
        verify(outboxProcessingService).recordFailure(
                1L,
                "Injected processing failure"
        );

        // Scheduler must continue despite both failures.
        verify(outboxProcessingService).processEvent(2L);

        // Second event should not have failure recorded.
        verify(outboxProcessingService, never())
                .recordFailure(eq(2L), any());
    }
}