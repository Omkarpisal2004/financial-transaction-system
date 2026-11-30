-- Add transaction_id only if it does not exist
SET @sql = IF(
    NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'idempotency_records'
          AND column_name = 'transaction_id'
    ),
    'ALTER TABLE idempotency_records ADD COLUMN transaction_id VARCHAR(36) DEFAULT NULL',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;


-- Add user_id only if it does not exist
SET @sql = IF(
    NOT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'idempotency_records'
          AND column_name = 'user_id'
    ),
    'ALTER TABLE idempotency_records ADD COLUMN user_id BIGINT DEFAULT NULL',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;


-- Ensure unique index on transaction_id
SET @sql = IF(
    NOT EXISTS (
        SELECT 1
        FROM information_schema.statistics
        WHERE table_schema = DATABASE()
          AND table_name = 'idempotency_records'
          AND column_name = 'transaction_id'
          AND non_unique = 0
    ),
    'ALTER TABLE idempotency_records ADD UNIQUE KEY uk_idempotency_transaction_id (transaction_id)',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;


-- Ensure index on user_id
SET @sql = IF(
    NOT EXISTS (
        SELECT 1
        FROM information_schema.statistics
        WHERE table_schema = DATABASE()
          AND table_name = 'idempotency_records'
          AND column_name = 'user_id'
    ),
    'ALTER TABLE idempotency_records ADD KEY idx_idempotency_user_id (user_id)',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;


-- Ensure foreign key on user_id
SET @sql = IF(
    NOT EXISTS (
        SELECT 1
        FROM information_schema.key_column_usage
        WHERE table_schema = DATABASE()
          AND table_name = 'idempotency_records'
          AND column_name = 'user_id'
          AND referenced_table_name = 'users'
    ),
    'ALTER TABLE idempotency_records ADD CONSTRAINT fk_idempotency_user FOREIGN KEY (user_id) REFERENCES users(id)',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;