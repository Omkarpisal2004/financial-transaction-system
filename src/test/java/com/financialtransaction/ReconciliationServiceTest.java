package com.financialtransaction;

import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.audit.repository.AuditLogRepository;
import com.financialtransaction.ledger.entity.EntryType;
import com.financialtransaction.ledger.entity.LedgerEntry;
import com.financialtransaction.ledger.repository.LedgerEntryRepository;
import com.financialtransaction.reconciliation.dto.ReconciliationReport;
import com.financialtransaction.reconciliation.dto.TransferReconciliationItem;
import com.financialtransaction.reconciliation.repository.ReconciliationExceptionRepository;
import com.financialtransaction.reconciliation.repository.ReconciliationRunRepository;
import com.financialtransaction.transfer.entity.Transfer;
import com.financialtransaction.transfer.entity.TransferStatus;
import com.financialtransaction.transfer.repository.TransferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.financialtransaction.reconciliation.entity.Reconciliation;
import com.financialtransaction.reconciliation.service.ReconciliationProcessingService;

import java.util.Optional;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock
    private TransferRepository transferRepository;

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    @InjectMocks
    private ReconciliationProcessingService processingService;

    @Mock
    private AccountRepository accountRepository;


    @Mock
    private ReconciliationRunRepository runRepository;

    @Mock
    private ReconciliationExceptionRepository exceptionRepository;

    @Mock
    private AuditLogRepository auditLogRepository;

    private Account sender;
    private Account receiver;
    private Transfer successfulTransfer;
    private Reconciliation reconciliationRun;

    @BeforeEach
    void setUp() {
        sender = new Account();
        sender.setId(1L);

        receiver = new Account();
        receiver.setId(2L);

        successfulTransfer = new Transfer();
        successfulTransfer.setId(100L);
        successfulTransfer.setTransactionId("TX-100");
        successfulTransfer.setFromAccount(sender);
        successfulTransfer.setToAccount(receiver);
        successfulTransfer.setAmount(new BigDecimal("2000.0000"));
        successfulTransfer.setStatus(TransferStatus.SUCCESS);
        reconciliationRun = new Reconciliation();
        reconciliationRun.setStatus(Reconciliation.RunStatus.PROCESSING);

        when(runRepository.findByIdForUpdate(1L))
                .thenReturn(Optional.of(reconciliationRun));

        when(accountRepository.findAll())
                .thenReturn(List.of());
    }


    @Test
    void successfulTransferWithCorrectLedgerEntries_shouldReconcile() {
        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");
        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.successfulTransfers());
        assertEquals(1, report.reconciledTransfers());
        assertEquals(0, report.inconsistentTransfers());
        assertTrue(report.discrepancies().isEmpty());
    }

    @Test
    void successfulTransferWithMissingLedgerEntries_shouldReportException() {
        mockRepositories(List.of(successfulTransfer), List.of());

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.successfulTransfers());
        assertEquals(0, report.reconciledTransfers());
        assertEquals(1, report.inconsistentTransfers());

        TransferReconciliationItem item = report.discrepancies().getFirst();

        assertEquals(100L, item.transferId());
        assertFalse(item.reconciled());
        assertTrue(item.discrepancies().contains(
                "EXPECTED_2_LEDGER_ENTRIES_BUT_FOUND_0"));
    }

    @Test
    void duplicateDebit_shouldReportException() {
        LedgerEntry debit1 = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");
        LedgerEntry debit2 = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");
        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit1, debit2, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        List<String> issues = report.discrepancies().getFirst().discrepancies();

        assertTrue(issues.contains("EXPECTED_2_LEDGER_ENTRIES_BUT_FOUND_3"));
        assertTrue(issues.contains("EXPECTED_1_DEBIT_BUT_FOUND_2"));
    }

    @Test
    void incorrectDebitAmount_shouldReportException() {
        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "1500.0000");
        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());
        assertTrue(report.discrepancies().getFirst()
                .discrepancies().contains("DEBIT_AMOUNT_MISMATCH"));
    }

    @Test
    void incorrectDebitAccount_shouldReportException() {
        Account wrongAccount = new Account();
        wrongAccount.setId(3L);

        LedgerEntry debit = entry(
                successfulTransfer, wrongAccount, EntryType.DEBIT, "2000.0000");
        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());
        assertTrue(report.discrepancies().getFirst()
                .discrepancies().contains("DEBIT_ACCOUNT_MISMATCH"));
    }

    @Test
    void failedTransferWithLedgerEntries_shouldReportException() {
        successfulTransfer.setStatus(TransferStatus.FAILED);

        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());
        assertTrue(report.discrepancies().getFirst()
                .discrepancies().contains(
                        "FAILED_TRANSFER_HAS_LEDGER_ENTRIES"));
    }

    @Test
    void ledgerEntryReferencingUnknownTransfer_shouldReportException() {
        Transfer unknownTransfer = new Transfer();
        unknownTransfer.setId(999L);

        LedgerEntry orphan = entry(
                unknownTransfer, sender, EntryType.DEBIT, "500.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(orphan)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(2, report.inconsistentTransfers());

        assertTrue(report.discrepancies().stream()
                .anyMatch(item ->
                        item.transferId().equals(999L)
                                && item.discrepancies().contains(
                                "LEDGER_ENTRIES_REFERENCE_UNKNOWN_TRANSFER")));
    }

    private LedgerEntry entry(
            Transfer transfer,
            Account account,
            EntryType type,
            String amount) {

        return new LedgerEntry(
                transfer,
                account,
                type,
                new BigDecimal(amount)
        );
    }

    private void mockRepositories(
            List<Transfer> transfers,
            List<LedgerEntry> entries
    ) {
        when(transferRepository.findAll()).thenReturn(transfers);
        when(ledgerEntryRepository.findAll()).thenReturn(entries);
    }

    @Test
    void missingDebit_shouldReportException() {
        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        List<String> issues =
                report.discrepancies().getFirst().discrepancies();

        assertTrue(issues.contains("EXPECTED_2_LEDGER_ENTRIES_BUT_FOUND_1"));
        assertTrue(issues.contains("EXPECTED_1_DEBIT_BUT_FOUND_0"));
    }

    @Test
    void missingCredit_shouldReportException() {
        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        List<String> issues =
                report.discrepancies().getFirst().discrepancies();

        assertTrue(issues.contains("EXPECTED_2_LEDGER_ENTRIES_BUT_FOUND_1"));
        assertTrue(issues.contains("EXPECTED_1_CREDIT_BUT_FOUND_0"));
    }

    @Test
    void incorrectCreditAmount_shouldReportException() {
        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");

        LedgerEntry credit = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "1500.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        assertTrue(report.discrepancies().getFirst()
                .discrepancies().contains("CREDIT_AMOUNT_MISMATCH"));
    }

    @Test
    void incorrectCreditAccount_shouldReportException() {
        Account wrongAccount = new Account();
        wrongAccount.setId(3L);

        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");

        LedgerEntry credit = entry(
                successfulTransfer, wrongAccount, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        assertTrue(report.discrepancies().getFirst()
                .discrepancies().contains("CREDIT_ACCOUNT_MISMATCH"));
    }
    @Test
    void duplicateCredit_shouldReportException() {
        LedgerEntry debit = entry(
                successfulTransfer, sender, EntryType.DEBIT, "2000.0000");

        LedgerEntry credit1 = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        LedgerEntry credit2 = entry(
                successfulTransfer, receiver, EntryType.CREDIT, "2000.0000");

        mockRepositories(
                List.of(successfulTransfer),
                List.of(debit, credit1, credit2)
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(1, report.inconsistentTransfers());

        List<String> issues =
                report.discrepancies().getFirst().discrepancies();

        assertTrue(issues.contains("EXPECTED_2_LEDGER_ENTRIES_BUT_FOUND_3"));
        assertTrue(issues.contains("EXPECTED_1_CREDIT_BUT_FOUND_2"));
    }

    @Test
    void successfulTransfersCount_shouldIncludeOnlySuccessStatus() {

        Transfer failedTransfer = new Transfer();
        failedTransfer.setId(101L);
        failedTransfer.setFromAccount(sender);
        failedTransfer.setToAccount(receiver);
        failedTransfer.setAmount(new BigDecimal("1000.0000"));
        failedTransfer.setStatus(TransferStatus.FAILED);

        Transfer pendingTransfer = new Transfer();
        pendingTransfer.setId(102L);
        pendingTransfer.setFromAccount(sender);
        pendingTransfer.setToAccount(receiver);
        pendingTransfer.setAmount(new BigDecimal("500.0000"));
        pendingTransfer.setStatus(TransferStatus.PENDING);

        mockRepositories(
                List.of(successfulTransfer, failedTransfer, pendingTransfer),
                List.of()
        );

        ReconciliationReport report =
                processingService.process(1L);

        assertEquals(3, report.transfersChecked());
        assertEquals(1, report.successfulTransfers());
    }
}

