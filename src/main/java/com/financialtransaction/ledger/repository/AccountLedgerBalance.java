package com.financialtransaction.ledger.repository;

import java.math.BigDecimal;

public interface AccountLedgerBalance {

    Long getAccountId();

    BigDecimal getLedgerBalance();
}