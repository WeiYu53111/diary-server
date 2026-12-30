-- 停止旧服务并备份后执行一次。唯一索引会阻止存在重复 ID 的库继续升级。
ALTER TABLE diary
    ADD UNIQUE KEY uq_diary_owner_id (open_id, diary_id),
    ADD COLUMN sync_seq BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN sync_operation CHAR(36) NULL,
    ADD INDEX idx_diary_changes (open_id, sync_seq);

UPDATE diary SET sync_seq = id, db_update_time = db_update_time;
CREATE TABLE diary_sync_clock (
    singleton TINYINT PRIMARY KEY,
    seq BIGINT NOT NULL,
    epoch CHAR(36) NOT NULL
) ENGINE=InnoDB;
INSERT INTO diary_sync_clock SELECT 1, COALESCE(MAX(id),0), UUID() FROM diary;

-- 同一事务内持有时钟行锁直至提交，避免并发提交顺序颠倒导致客户端漏读。
DELIMITER //
CREATE TRIGGER diary_seq_insert BEFORE INSERT ON diary FOR EACH ROW
BEGIN
    UPDATE diary_sync_clock SET seq = seq + 1 WHERE singleton = 1;
    SET NEW.sync_seq = (SELECT seq FROM diary_sync_clock WHERE singleton = 1);
END//
CREATE TRIGGER diary_seq_update BEFORE UPDATE ON diary FOR EACH ROW
BEGIN
    UPDATE diary_sync_clock SET seq = seq + 1 WHERE singleton = 1;
    SET NEW.sync_seq = (SELECT seq FROM diary_sync_clock WHERE singleton = 1);
END//
DELIMITER ;
