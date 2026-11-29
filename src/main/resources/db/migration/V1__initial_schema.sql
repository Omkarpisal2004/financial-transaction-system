CREATE TABLE users (
                       id BIGINT NOT NULL AUTO_INCREMENT,
                       created_at DATETIME(6) NOT NULL,
                       email VARCHAR(255) NOT NULL,
                       name VARCHAR(100) NOT NULL,
                       password_hash VARCHAR(255) NOT NULL,
                       status ENUM('ACTIVE','BLOCKED') NOT NULL,
                       updated_at DATETIME(6) NOT NULL,
                       role ENUM('ADMIN','USER') NOT NULL,
                       token_version INT NOT NULL,
                       PRIMARY KEY (id),
                       UNIQUE KEY uk_user_email (email)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE accounts (
                          id BIGINT NOT NULL AUTO_INCREMENT,
                          account_number VARCHAR(20) NOT NULL,
                          balance DECIMAL(19,4) NOT NULL,
                          created_at DATETIME(6) NOT NULL,
                          currency ENUM('INR') NOT NULL,
                          status ENUM('ACTIVE','BLOCKED','CLOSED') NOT NULL,
                          updated_at DATETIME(6) NOT NULL,
                          version BIGINT NOT NULL,
                          user_id BIGINT NOT NULL,
                          account_type ENUM('CURRENT','SAVINGS') NOT NULL,
                          PRIMARY KEY (id),
                          UNIQUE KEY uk_account_account_number (account_number),
                          KEY idx_account_user_id (user_id),
                          CONSTRAINT fk_account_user FOREIGN KEY (user_id) REFERENCES users(id),
                          CONSTRAINT chk_account_balance_non_negative CHECK (balance >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE reconciliation_runs (
                                     id BIGINT NOT NULL AUTO_INCREMENT,
                                     completed_at DATETIME(6) DEFAULT NULL,
                                     exception_count INT NOT NULL,
                                     reconciled_count INT NOT NULL,
                                     started_at DATETIME(6) NOT NULL,
                                     status ENUM('COMPLETED','FAILED','PROCESSING','RUNNING') NOT NULL,
                                     transfers_checked INT NOT NULL,
                                     processing_started_at DATETIME(6) DEFAULT NULL,
                                     PRIMARY KEY (id),
                                     KEY idx_reconciliation_run_started_at (started_at),
                                     KEY idx_recon_status_processing_started_at (status, processing_started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE transfers (
                           id BIGINT NOT NULL AUTO_INCREMENT,
                           amount DECIMAL(19,4) NOT NULL,
                           created_at DATETIME(6) NOT NULL,
                           failure_reason VARCHAR(255) DEFAULT NULL,
                           status ENUM('FAILED','PENDING','SUCCESS') NOT NULL,
                           transaction_id VARCHAR(36) NOT NULL,
                           updated_at DATETIME(6) NOT NULL,
                           from_account_id BIGINT NOT NULL,
                           to_account_id BIGINT NOT NULL,
                           PRIMARY KEY (id),
                           UNIQUE KEY uk_transfer_transaction_id (transaction_id),
                           KEY idx_transfer_from_account (from_account_id),
                           KEY idx_transfer_to_account (to_account_id),
                           KEY idx_transfer_status (status),
                           CONSTRAINT fk_transfer_from_account FOREIGN KEY (from_account_id) REFERENCES accounts(id),
                           CONSTRAINT fk_transfer_to_account FOREIGN KEY (to_account_id) REFERENCES accounts(id),
                           CONSTRAINT chk_transfer_amount_positive CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE ledger_entries (
                                id BIGINT NOT NULL AUTO_INCREMENT,
                                amount DECIMAL(19,4) NOT NULL,
                                created_at DATETIME(6) NOT NULL,
                                entry_type ENUM('CREDIT','DEBIT') NOT NULL,
                                account_id BIGINT NOT NULL,
                                transfer_id BIGINT DEFAULT NULL,
                                PRIMARY KEY (id),
                                KEY idx_ledger_account_id (account_id),
                                KEY idx_ledger_transfer_id (transfer_id),
                                CONSTRAINT fk_ledger_account FOREIGN KEY (account_id) REFERENCES accounts(id),
                                CONSTRAINT fk_ledger_transfer FOREIGN KEY (transfer_id) REFERENCES transfers(id),
                                CONSTRAINT chk_ledger_amount_positive CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE audit_logs (
                            id BIGINT NOT NULL AUTO_INCREMENT,
                            action VARCHAR(50) NOT NULL,
                            details TEXT,
                            result VARCHAR(20) NOT NULL,
                            timestamp DATETIME(6) NOT NULL,
                            transaction_id VARCHAR(36) DEFAULT NULL,
                            user_id BIGINT DEFAULT NULL,
                            PRIMARY KEY (id),
                            KEY idx_audit_user_id (user_id),
                            KEY idx_audit_transaction_id (transaction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE idempotency_records (
                                     id BIGINT NOT NULL AUTO_INCREMENT,
                                     created_at DATETIME(6) NOT NULL,
                                     idempotency_key VARCHAR(100) NOT NULL,
                                     request_hash VARCHAR(64) NOT NULL,
                                     response_body TINYTEXT,
                                     status ENUM('COMPLETED','FAILED','IN_PROGRESS') NOT NULL,
                                     updated_at DATETIME(6) DEFAULT NULL,
                                     transaction_id VARCHAR(36) DEFAULT NULL,
                                     user_id BIGINT DEFAULT NULL,
                                     PRIMARY KEY (id),
                                     UNIQUE KEY uk_idempotency_key (idempotency_key),
                                     UNIQUE KEY UKkbf9vruhmypgd38jkok7j3lyx (transaction_id),
                                     KEY idx_idempotency_created_at (created_at),
                                     KEY idx_idempotency_user_id (user_id),
                                     CONSTRAINT fk_idempotency_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE outbox_events (
                               id BIGINT NOT NULL AUTO_INCREMENT,
                               action ENUM('DEPOSIT_COMPLETED','RECONCILIATION_RUN','TRANSFER_COMPLETED','TRANSFER_FAILED') NOT NULL,
                               attempts INT NOT NULL,
                               created_at DATETIME(6) NOT NULL,
                               details TEXT NOT NULL,
                               last_attempt_at DATETIME(6) DEFAULT NULL,
                               last_error TEXT,
                               next_attempt_at DATETIME(6) NOT NULL,
                               processed_at DATETIME(6) DEFAULT NULL,
                               result ENUM('FAILED','FAILURE','SUCCESS') NOT NULL,
                               status ENUM('FAILED','PENDING','PROCESSED','PROCESSING') NOT NULL,
                               transaction_id VARCHAR(36) DEFAULT NULL,
                               user_id BIGINT NOT NULL,
                               PRIMARY KEY (id),
                               KEY idx_outbox_status_next_attempt (status, next_attempt_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;


CREATE TABLE reconciliation_exceptions (
                                           id BIGINT NOT NULL AUTO_INCREMENT,
                                           description TEXT NOT NULL,
                                           detected_at DATETIME(6) NOT NULL,
                                           exception_type VARCHAR(100) NOT NULL,
                                           resolved_at DATETIME(6) DEFAULT NULL,
                                           status ENUM('INVESTIGATING','OPEN','RESOLVED') NOT NULL,
                                           transaction_id VARCHAR(36) DEFAULT NULL,
                                           transfer_id BIGINT DEFAULT NULL,
                                           reconciliation_run_id BIGINT NOT NULL,
                                           PRIMARY KEY (id),
                                           KEY idx_recon_exception_run_id (reconciliation_run_id),
                                           KEY idx_recon_exception_transfer_id (transfer_id),
                                           KEY idx_recon_exception_status (status),
                                           CONSTRAINT FKmonkyr1ij3yx0r4g7dmpcy59q
                                               FOREIGN KEY (reconciliation_run_id) REFERENCES reconciliation_runs(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;