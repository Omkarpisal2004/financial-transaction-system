package com.financialtransaction.transfer.service;

import com.financialtransaction.audit.entity.AuditAction;
import com.financialtransaction.audit.entity.AuditResult;
import com.financialtransaction.audit.service.AuditService;
import com.financialtransaction.idempotency.entity.IdempotencyRecord;
import com.financialtransaction.idempotency.entity.IdempotencyStatus;
import com.financialtransaction.idempotency.service.IdempotencyService;
import com.financialtransaction.idempotency.util.HashUtil;
import com.financialtransaction.security.userdetails.UserPrincipal;
import com.financialtransaction.transfer.dto.TransferRequest;
import com.financialtransaction.transfer.dto.TransferResponse;
import com.financialtransaction.transfer.entity.Transfer;
import com.financialtransaction.transfer.entity.TransferStatus;
import com.financialtransaction.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Service
public class TransferService {

    private static final Logger logger =
            LoggerFactory.getLogger(TransferService.class);

    private final TransferRepository transferRepository;
    private final IdempotencyService idempotencyService;
    private final TransferInitiationService transferInitiationService;
    private final TransferProcessingService transferProcessingService;
    private final TransferFailureService transferFailureService;
    private final ObjectMapper objectMapper;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;

    public TransferService(
            TransferRepository transferRepository,
            IdempotencyService idempotencyService,
            TransferInitiationService transferInitiationService,
            TransferProcessingService transferProcessingService,
            TransferFailureService transferFailureService,
            ObjectMapper objectMapper,
            AuditService auditService,
            MeterRegistry meterRegistry
    ) {
        this.transferRepository = transferRepository;
        this.idempotencyService = idempotencyService;
        this.transferInitiationService = transferInitiationService;
        this.transferProcessingService = transferProcessingService;
        this.transferFailureService = transferFailureService;
        this.objectMapper = objectMapper;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
    }


    public TransferResponse createTransferIdempotent(
            String idempotencyKey,
            TransferRequest request
    ) {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException(
                    "Idempotency-Key is required"
            );
        }

        Long currentUserId = getCurrentUserId();

        String requestHash = calculateRequestHash(request);

        // STEP 1: Check whether this key already exists.
        var existing = idempotencyService.findByKey(idempotencyKey);

        if (existing.isPresent()) {

            verifyIdempotencyOwnership(
                    existing.get(),
                    currentUserId
            );

            return handleExistingRequest(
                    existing.get(),
                    requestHash,
                    idempotencyKey,
                    request,
                    currentUserId
            );
        }

        String transactionId = UUID.randomUUID().toString();

        // STEP 2: Save IN_PROGRESS independently.
        try {
            idempotencyService.createInProgress(
                    idempotencyKey,
                    requestHash,
                    transactionId,
                    currentUserId
            );

        } catch (DataIntegrityViolationException exception) {

            // Another concurrent request may have inserted the same key.
            var concurrentRecord =
                    idempotencyService.findByKey(idempotencyKey);

            if (concurrentRecord.isPresent()) {

                verifyIdempotencyOwnership(
                        concurrentRecord.get(),
                        currentUserId
                );

                return handleExistingRequest(
                        concurrentRecord.get(),
                        requestHash,
                        idempotencyKey,
                        request,
                        currentUserId
                );
            }

            throw exception;
        }

        TransferResponse response;

        // STAGE A: Financial processing
        try {

            // STEP 3: Create PENDING transfer independently.
            transferInitiationService.createPendingTransfer(
                    request,
                    transactionId
            );

            // STEP 4: Process transfer atomically.
            response = processTransferWithMetrics(
                    transactionId,
                    request,
                    currentUserId
            );

        } catch (RuntimeException exception) {

            logger.error(
                    "Transfer processing failed: transactionId={}, reason={}",
                    transactionId,
                    exception.getMessage(),
                    exception
            );

            boolean transferMarkedFailed = false;

            // STEP 5: Attempt PENDING -> FAILED transition.
            try {

                transferFailureService.markFailed(
                        transactionId,
                        exception.getMessage()
                );

                transferMarkedFailed = true;

            } catch (RuntimeException failureException) {

                logger.error(
                        "Could not mark transfer as FAILED: transactionId={}",
                        transactionId,
                        failureException
                );

                exception.addSuppressed(failureException);
            }

            // CASE A: This request successfully marked transfer FAILED.
            if (transferMarkedFailed) {

                meterRegistry.counter("transfers.failure").increment();

                try {
                    idempotencyService.markFailed(
                            idempotencyKey,
                            currentUserId
                    );

                } catch (RuntimeException failureException) {

                    logger.error(
                            "Failed to update idempotency record: transactionId={}",
                            transactionId,
                            failureException
                    );

                    exception.addSuppressed(failureException);
                }

                try {
                    auditService.log(
                            currentUserId,
                            AuditAction.TRANSFER_FAILED,
                            transactionId,
                            AuditResult.FAILURE,
                            exception.getMessage()
                    );

                } catch (RuntimeException auditException) {

                    logger.error(
                            "Failed to persist transfer failure audit",
                            auditException
                    );

                    exception.addSuppressed(auditException);
                }

                throw exception;
            }

            // CASE B: Failure transition did not succeed.
            // Another request may have processed this transfer meanwhile.
            Transfer latestTransfer = transferRepository
                    .findByTransactionId(transactionId)
                    .orElse(null);

            if (latestTransfer != null) {

                // Another request successfully completed the transfer.
                if (latestTransfer.getStatus() == TransferStatus.SUCCESS) {

                    TransferResponse recoveredResponse =
                            TransferResponse.from(latestTransfer);

                    try {
                        String responseBody =
                                objectMapper.writeValueAsString(recoveredResponse);

                        idempotencyService.markCompleted(
                                idempotencyKey,
                                currentUserId,
                                responseBody
                        );


                    } catch (Exception completionException) {

                        logger.error(
                                "Transfer succeeded but idempotency recovery failed: transactionId={}",
                                transactionId,
                                completionException
                        );
                    }

                    return recoveredResponse;
                }

                // Another request already marked the transfer FAILED.
                if (latestTransfer.getStatus() == TransferStatus.FAILED) {

                    try {
                        idempotencyService.markFailed(
                                idempotencyKey,
                                currentUserId
                        );

                    } catch (RuntimeException failureException) {

                        logger.error(
                                "Failed to synchronize idempotency status: transactionId={}",
                                transactionId,
                                failureException
                        );

                        exception.addSuppressed(failureException);
                    }

                    throw exception;
                }
            }

            // PENDING or unknown state:
            // Do not blindly mark idempotency as FAILED.
            // Keep it IN_PROGRESS for a later recovery attempt.
            throw exception;
        }

        // STAGE B: Idempotency bookkeeping
        meterRegistry.counter("transfers.success").increment();

        try {

            String responseBody =
                    objectMapper.writeValueAsString(response);

            idempotencyService.markCompleted(
                    idempotencyKey,
                    currentUserId,
                    responseBody
            );

        } catch (Exception exception) {

            logger.error(
                    "Financial transfer succeeded but idempotency completion failed: transactionId={}",
                    transactionId,
                    exception
            );

            // Do not mark the successful transfer as FAILED.
            // Keep IN_PROGRESS for recovery.
        }

        logger.info(
                "Transfer completed successfully: transactionId={}",
                transactionId
        );

        return response;
    }

    private void verifyIdempotencyOwnership(
            IdempotencyRecord record,
            Long currentUserId
    ) {
        if (record.getUser() == null
                || !record.getUser().getId().equals(currentUserId)) {

            throw new AccessDeniedException(
                    "Idempotency key cannot be used by this user"
            );
        }
    }

    private TransferResponse handleExistingRequest(
            IdempotencyRecord existing,
            String requestHash,
            String idempotencyKey,
            TransferRequest request,
            Long currentUserId
    ) {

        verifyIdempotencyOwnership(
                existing,
                currentUserId
        );

        if (!existing.getRequestHash().equals(requestHash)) {
            throw new IllegalArgumentException(
                    "Idempotency key already used with a different request payload"
            );
        }

        // CASE 1: Request already completed
        if (existing.getStatus() == IdempotencyStatus.COMPLETED) {

            try {
                return objectMapper.readValue(
                        existing.getResponseBody(),
                        TransferResponse.class
                );

            } catch (Exception exception) {
                throw new IllegalStateException(
                        "Failed to deserialize stored transfer response",
                        exception
                );
            }
        }

        // CASE 2: Request is IN_PROGRESS
        if (existing.getStatus() == IdempotencyStatus.IN_PROGRESS) {

            String transactionId = existing.getTransactionId();

            if (transactionId == null || transactionId.isBlank()) {
                throw new IllegalStateException(
                        "Transaction ID missing for IN_PROGRESS idempotency record"
                );
            }

            Transfer transfer = transferRepository
                    .findByTransactionId(transactionId)
                    .orElse(null);

// Transfer missing means application may have crashed
// after creating IN_PROGRESS idempotency record.
            if (transfer == null) {

                try {
                    transferInitiationService.createPendingTransfer(
                            request,
                            transactionId
                    );

                } catch (DataIntegrityViolationException exception) {

                    // Another concurrent request may have inserted
                    // the same transaction ID.
                    transfer = transferRepository
                            .findByTransactionId(transactionId)
                            .orElse(null);

                    // If no transfer exists, this was not a recoverable
                    // duplicate transaction ID conflict.
                    if (transfer == null) {
                        throw exception;
                    }
                }

                // Fetch the newly created transfer if it was not
                // already retrieved after a concurrent insert.
                if (transfer == null) {
                    transfer = transferRepository
                            .findByTransactionId(transactionId)
                            .orElseThrow(() ->
                                    new IllegalStateException(
                                            "Transfer could not be created for idempotency key: "
                                                    + idempotencyKey
                                    )
                            );
                }
            }

            // CASE 2A: Transfer already succeeded
            if (transfer.getStatus() == TransferStatus.SUCCESS) {

                TransferResponse response = TransferResponse.from(transfer);

                try {
                    String responseBody =
                            objectMapper.writeValueAsString(response);

                    idempotencyService.markCompleted(
                            idempotencyKey,
                            currentUserId,
                            responseBody
                    );

                } catch (Exception exception) {

                    logger.error(
                            "Transfer succeeded but idempotency recovery failed: transactionId={}",
                            transactionId,
                            exception
                    );
                }

                return response;
            }

            // CASE 2B: Transfer is PENDING - attempt recovery
            if (transfer.getStatus() == TransferStatus.PENDING) {

                try {

                    TransferResponse response =
                            processTransferWithMetrics(
                                    transactionId,
                                    request,
                                    currentUserId
                            );
                    meterRegistry.counter("transfers.success").increment();

                    // Financial processing succeeded.
                    try {
                        String responseBody =
                                objectMapper.writeValueAsString(response);

                        idempotencyService.markCompleted(
                                idempotencyKey,
                                currentUserId,
                                responseBody
                        );

                    } catch (Exception exception) {

                        logger.error(
                                "Transfer recovered but idempotency completion failed: transactionId={}",
                                transactionId,
                                exception
                        );
                    }

                    return response;

                } catch (RuntimeException exception) {

                    logger.error(
                            "Pending transfer recovery failed: transactionId={}",
                            transactionId,
                            exception
                    );

                    // Try to mark the transfer FAILED.
                    try {

                        transferFailureService.markFailed(
                                transactionId,
                                exception.getMessage()
                        );

                        meterRegistry.counter("transfers.failure").increment();

                        try {
                            idempotencyService.markFailed(
                                    idempotencyKey,
                                    currentUserId
                            );

                        } catch (RuntimeException failureException) {

                            logger.error(
                                    "Failed to synchronize idempotency status: transactionId={}",
                                    transactionId,
                                    failureException
                            );

                            exception.addSuppressed(failureException);
                        }

                        try {
                            auditService.log(
                                    currentUserId,
                                    AuditAction.TRANSFER_FAILED,
                                    transactionId,
                                    AuditResult.FAILURE,
                                    exception.getMessage()
                            );

                        } catch (RuntimeException auditException) {

                            logger.error(
                                    "Failed to persist transfer failure audit",
                                    auditException
                            );

                            exception.addSuppressed(auditException);
                        }

                        throw exception;

                    } catch (RuntimeException failureException) {

                        if (failureException == exception) {
                            throw exception;
                        }

                        exception.addSuppressed(failureException);
                    }

                    // Failure transition did not succeed.
                    // Check the latest committed transfer status.
                    Transfer latestTransfer = transferRepository
                            .findByTransactionId(transactionId)
                            .orElse(null);

                    if (latestTransfer != null) {

                        // Another request may have completed successfully.
                        if (latestTransfer.getStatus() == TransferStatus.SUCCESS) {

                            TransferResponse recoveredResponse =
                                    TransferResponse.from(latestTransfer);

                            try {
                                String responseBody =
                                        objectMapper.writeValueAsString(
                                                recoveredResponse
                                        );
                                idempotencyService.markCompleted(
                                        idempotencyKey,
                                        currentUserId,
                                        responseBody
                                );

                            } catch (Exception completionException) {

                                logger.error(
                                        "Successful transfer response recovery failed: transactionId={}",
                                        transactionId,
                                        completionException
                                );
                            }

                            return recoveredResponse;
                        }

                        // Another request may already have marked it FAILED.
                        if (latestTransfer.getStatus() == TransferStatus.FAILED) {

                            try {
                                idempotencyService.markFailed(
                                        idempotencyKey,
                                        currentUserId
                                );

                            } catch (RuntimeException syncException) {

                                logger.error(
                                        "Failed to synchronize FAILED idempotency record",
                                        syncException
                                );

                                exception.addSuppressed(syncException);
                            }
                        }
                    }

                    // PENDING or unknown state:
                    // Do not blindly mark idempotency FAILED.
                    throw exception;
                }
            }

            // CASE 2C: Transfer already failed
            if (transfer.getStatus() == TransferStatus.FAILED) {

                try {
                    idempotencyService.markFailed(
                            idempotencyKey,
                            currentUserId
                    );

                } catch (RuntimeException exception) {

                    logger.error(
                            "Failed to synchronize idempotency FAILED status: transactionId={}",
                            transactionId,
                            exception
                    );
                }

                throw new IllegalStateException(
                        "Previous transfer failed: " + transactionId
                );
            }

            throw new IllegalStateException(
                    "Unexpected transfer status for transaction: " + transactionId
            );
        }

        // CASE 3: Previous idempotency request failed
        throw new IllegalStateException(
                "Previous request with this idempotency key failed: "
                        + idempotencyKey
        );
    }

    private TransferResponse processTransferWithMetrics(
            String transactionId,
            TransferRequest request,
            Long currentUserId
    ) {

        Timer.Sample sample = Timer.start(meterRegistry);

        try {
            return transferProcessingService.processTransfer(
                    transactionId,
                    request,
                    currentUserId
            );

        } finally {
            sample.stop(
                    meterRegistry.timer("transfers.processing.duration")
            );
        }
    }


    private String calculateRequestHash(TransferRequest request) {

        try {
            String payload = objectMapper.writeValueAsString(request);
            return HashUtil.sha256(payload);

        } catch (Exception exception) {
            throw new IllegalStateException(
                    "Failed to serialize transfer request",
                    exception
            );
        }
    }

    private Long getCurrentUserId() {

        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        UserPrincipal principal =
                (UserPrincipal) authentication.getPrincipal();

        return principal.getId();
    }

    public TransferResponse getByTransactionId(String transactionId) {

        Transfer transfer = transferRepository
                .findByTransactionId(transactionId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Transfer not found: " + transactionId
                        ));

        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        boolean isAdmin = authentication.getAuthorities()
                .contains(new SimpleGrantedAuthority("ROLE_ADMIN"));

        if (!isAdmin) {

            UserPrincipal principal =
                    (UserPrincipal) authentication.getPrincipal();

            Long currentUserId = principal.getId();

            Long fromUserId =
                    transfer.getFromAccount().getUser().getId();

            Long toUserId =
                    transfer.getToAccount().getUser().getId();

            if (!currentUserId.equals(fromUserId)
                    && !currentUserId.equals(toUserId)) {

                throw new AccessDeniedException(
                        "You do not have permission to view this transfer"
                );
            }
        }

        return TransferResponse.from(transfer);
    }
}