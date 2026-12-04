ALTER TABLE reconciliation_runs
    MODIFY COLUMN status
    ENUM('COMPLETED','FAILED','PROCESSING','RUNNING') NOT NULL;

SET @column_exists = (
    SELECT COUNT(*)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'reconciliation_runs'
      AND column_name = 'processing_started_at'
);

SET @sql = IF(
    @column_exists = 0,
    'ALTER TABLE reconciliation_runs ADD COLUMN processing_started_at DATETIME(6) DEFAULT NULL',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @index_exists = (
    SELECT COUNT(*)
    FROM information_schema.statistics
    WHERE table_schema = DATABASE()
      AND table_name = 'reconciliation_runs'
      AND index_name = 'idx_recon_status_processing_started_at'
);

SET @sql = IF(
    @index_exists = 0,
    'CREATE INDEX idx_recon_status_processing_started_at ON reconciliation_runs (status, processing_started_at)',
    'SELECT 1'
);

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
