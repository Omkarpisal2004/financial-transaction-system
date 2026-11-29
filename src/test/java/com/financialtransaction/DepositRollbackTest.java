package com.financialtransaction;

import com.financialtransaction.account.dto.DepositRequest;
import com.financialtransaction.account.entity.Account;
import com.financialtransaction.account.entity.AccountStatus;
import com.financialtransaction.account.entity.AccountType;
import com.financialtransaction.account.entity.Currency;
import com.financialtransaction.account.repository.AccountRepository;
import com.financialtransaction.account.service.DepositService;
import com.financialtransaction.ledger.repository.LedgerEntryRepository;
import com.financialtransaction.outbox.repository.OutboxEventRepository;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class DepositRollbackTest {

    private static final String TRIGGER_NAME =
            "test_fail_deposit_credit_insert";

    @Autowired
    private DepositService depositService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserDetailsService userDetailsService;

    private Long accountId;
    private BigDecimal initialBalance;
    private long initialLedgerCount;
    private String email;
    private long initialOutboxCount;

    @BeforeEach
    void setUp() {

        dropFailureTrigger();

        String uniqueId = UUID.randomUUID().toString();
        email = "deposit-rollback-" + uniqueId + "@example.com";

        User user = new User();
        user.setName("Deposit Rollback Test User");
        user.setEmail(email);
        user.setPasswordHash("test-password-hash");
        user.setStatus(UserStatus.ACTIVE);
        user.setRole(UserRole.USER);

        user = userRepository.saveAndFlush(user);

        Account account = new Account();
        account.setUser(user);
        account.setAccountNumber("3" + randomDigits(11));
        account.setBalance(new BigDecimal("5000.0000"));
        account.setCurrency(Currency.INR);
        account.setStatus(AccountStatus.ACTIVE);
        account.setAccountType(AccountType.SAVINGS);

        account = accountRepository.saveAndFlush(account);

        accountId = account.getId();
        initialBalance = account.getBalance();

        initialLedgerCount = ledgerEntryRepository.count();
        initialOutboxCount = outboxEventRepository.count();

        UserDetails userDetails =
                userDetailsService.loadUserByUsername(email);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        userDetails,
                        null,
                        userDetails.getAuthorities()
                )
        );

        createFailureTrigger();
    }

    @AfterEach
    void tearDown() {
        dropFailureTrigger();
        SecurityContextHolder.clearContext();
    }

    @Test
    void depositShouldRollbackBalanceWhenLedgerInsertFails() {

        DepositRequest request =
                new DepositRequest(new BigDecimal("1000.00"));

        RuntimeException exception = assertThrows(
                RuntimeException.class,
                () -> depositService.deposit(accountId, request)
        );

        assertTrue(
                containsInjectedFailure(exception),
                "Expected the injected CREDIT ledger database failure"
        );

        BigDecimal actualBalance = getBalance(accountId);

        assertEquals(
                0,
                initialBalance.compareTo(actualBalance),
                "Account balance must be restored after rollback"
        );

        long finalLedgerCount = ledgerEntryRepository.count();

        assertEquals(
                initialLedgerCount,
                finalLedgerCount,
                "Ledger entry must not persist after rollback"
        );

        long creditEntryCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM ledger_entries
                WHERE account_id = ?
                AND entry_type = ?
                """,
                Long.class,
                accountId,
                "CREDIT"
        );

        assertEquals(
                0,
                creditEntryCount,
                "No CREDIT ledger entry should persist"
        );
        assertEquals(
                initialOutboxCount,
                outboxEventRepository.count(),
                "Outbox event must not persist when deposit transaction rolls back"
        );
    }

    private BigDecimal getBalance(Long id) {
        return jdbcTemplate.queryForObject(
                "SELECT balance FROM accounts WHERE id = ?",
                BigDecimal.class,
                id
        );
    }

    private void createFailureTrigger() {
        jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_deposit_credit_insert
                BEFORE INSERT ON ledger_entries
                FOR EACH ROW
                BEGIN
                    IF NEW.entry_type = 'CREDIT' THEN
                        SIGNAL SQLSTATE '45000'
                        SET MESSAGE_TEXT = 'Injected deposit credit ledger failure';
                    END IF;
                END
                """);
    }

    private void dropFailureTrigger() {
        jdbcTemplate.execute(
                "DROP TRIGGER IF EXISTS " + TRIGGER_NAME
        );
    }

    private boolean containsInjectedFailure(Throwable exception) {

        Throwable current = exception;

        while (current != null) {
            if (current.getMessage() != null
                    && current.getMessage().contains(
                    "Injected deposit credit ledger failure"
            )) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    private String randomDigits(int length) {
        StringBuilder digits = new StringBuilder();

        for (int i = 0; i < length; i++) {
            digits.append((int) (Math.random() * 10));
        }

        return digits.toString();
    }
}