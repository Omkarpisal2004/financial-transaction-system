CREATE TABLE IF NOT EXISTS outbox_events (
                                             id BIGINT NOT NULL AUTO_INCREMENT,
                                             action ENUM(
                                             'DEPOSIT_COMPLETED',
                                             'RECONCILIATION_RUN',
                                             'TRANSFER_COMPLETED',
                                             'TRANSFER_FAILED'
) NOT NULL,
    attempts INT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    details TEXT NOT NULL,
    last_attempt_at DATETIME(6) DEFAULT NULL,
    last_error TEXT,
    next_attempt_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6) DEFAULT NULL,
    result ENUM('FAILED', 'FAILURE', 'SUCCESS') NOT NULL,
    status ENUM('FAILED', 'PENDING', 'PROCESSED', 'PROCESSING') NOT NULL,
    transaction_id VARCHAR(36) DEFAULT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (id),
    KEY idx_outbox_status_next_attempt (status, next_attempt_at)
    ) ENGINE=InnoDB
    DEFAULT CHARSET=utf8mb4
    COLLATE=utf8mb4_0900_ai_ci;