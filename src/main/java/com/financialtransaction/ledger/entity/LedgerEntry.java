package com.financialtransaction.ledger.entity;

import com.financialtransaction.account.entity.Account;
import com.financialtransaction.transfer.entity.Transfer;
import jakarta.persistence.*;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Entity
@Table(
        name = "ledger_entries",
        indexes = {
                @Index(name = "idx_ledger_account_id", columnList = "account_id"),
                @Index(name = "idx_ledger_transfer_id", columnList = "transfer_id")
        }
)
public class LedgerEntry {

    // Required by JPA
    protected LedgerEntry() {
    }

    // Constructor for creating immutable ledger entries
    public LedgerEntry(
            Transfer transfer,
            Account account,
            EntryType entryType,
            BigDecimal amount) {

        this.transfer = transfer;
        this.account = account;
        this.entryType = entryType;
        this.amount = amount;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "transfer_id",
            foreignKey = @ForeignKey(name = "fk_ledger_transfer")
    )
    private Transfer transfer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "account_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_ledger_account")
    )
    private Account account;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 10)
    private EntryType entryType;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}