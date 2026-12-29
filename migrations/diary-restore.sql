CREATE TABLE IF NOT EXISTS diary_restore_log (
    task_id CHAR(36) PRIMARY KEY,
    open_id VARCHAR(64) NOT NULL,
    restored INT NOT NULL,
    photos INT NOT NULL,
    missing INT NOT NULL,
    finished_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_restore_owner (open_id,finished_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
