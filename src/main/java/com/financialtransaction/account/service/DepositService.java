package com.financialtransaction.account.service;

import com.financialtransaction.account.dto.DepositRequest;
import com.financialtransaction.account.dto.DepositResponse;
import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.entity.AccountStatus;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.audit.entity.AuditAction;
import com.financialtransaction.audit.entity.AuditResult;
import com.financialtransaction.ledger.entity.EntryType;
import com.financialtransaction.ledger.entity.LedgerEntry;
import com.financialtransaction.ledger.repository.LedgerEntryRepository;
import com.financialtransaction.outbox.entity.OutboxEvent;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
import com.financialtransaction.security.userdetails.UserPrincipal;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;



import java.math.BigDecimal;

@Service
public class DepositService {

    private final AccountRepository accountRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final OutboxEventRepository outboxEventRepository;

    public DepositService(
            AccountRepository accountRepository,
            LedgerEntryRepository ledgerEntryRepository,
            OutboxEventRepository outboxEventRepository
    ) {
        this.accountRepository = accountRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public DepositResponse deposit(Long accountId, DepositRequest request) {

        // 1. Validate the deposit request
        if (request == null || request.amount() == null) {
            throw new IllegalArgumentException("Deposit amount is required");
        }

        BigDecimal amount = request.amount();

        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException(
                    "Deposit amount must be greater than zero"
            );
        }

        if (amount.scale() > 2) {
            throw new IllegalArgumentException(
                    "Amount cannot have more than 2 decimal places"
            );
        }

        // 2. Get the authenticated user
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new AccessDeniedException(
                    "Authenticated user is required to deposit money"
            );
        }

        Long currentUserId = principal.getId();

        // 3. Lock the account before updating its balance
        Account account = accountRepository.findByIdForUpdate(accountId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Account not found: " + accountId
                        )
                );

        // 4. Verify account ownership
        if (account.getUser() == null
                || !account.getUser().getId().equals(currentUserId)) {
            throw new AccessDeniedException(
                    "You do not have permission to deposit into this account"
            );
        }

        // 5. Only active accounts can receive deposits
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new IllegalStateException(
                    "Deposits are allowed only for active accounts"
            );
        }

        // 6. Calculate the updated balance
        BigDecimal currentBalance = account.getBalance();
        BigDecimal updatedBalance = currentBalance.add(amount);

        account.setBalance(updatedBalance);

        Account savedAccount = accountRepository.save(account);

        // 7. Create the credit ledger entry
        LedgerEntry ledgerEntry = new LedgerEntry(
                null,
                account,
                EntryType.CREDIT,
                amount
        );

        ledgerEntryRepository.save(ledgerEntry);

        // 8. Record the audit event
        // Persist audit event in the same financial transaction.
        OutboxEvent outboxEvent = new OutboxEvent(
                currentUserId,
                AuditAction.DEPOSIT_COMPLETED,
                null,
                AuditResult.SUCCESS,
                "Deposited " + amount
                        + " " + savedAccount.getCurrency().name()
                        + " into account ID " + savedAccount.getId()
        );

        outboxEventRepository.save(outboxEvent);

        // 9. Return the deposit result
        return DepositResponse.from(savedAccount, amount);
    }
}