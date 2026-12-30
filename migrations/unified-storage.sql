-- 已执行 diary-sync.sql 的旧库在停写和备份后执行一次。
ALTER TABLE todo_item
    ADD COLUMN client_id CHAR(36) NULL,
    ADD COLUMN sync_seq BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN sync_operation CHAR(36) NULL,
    ADD UNIQUE KEY uq_todo_client (open_id,client_id),
    ADD INDEX idx_todo_sync (open_id,sync_seq);
UPDATE todo_item SET client_id=UUID(), sync_seq=id, db_update_time=db_update_time;
CREATE TABLE todo_sync_clock (
    singleton TINYINT PRIMARY KEY,
    seq BIGINT NOT NULL,
    epoch CHAR(36) NOT NULL
) ENGINE=InnoDB;
INSERT INTO todo_sync_clock SELECT 1, COALESCE(MAX(id),0), UUID() FROM todo_item;
DELIMITER //
CREATE TRIGGER todo_seq_insert BEFORE INSERT ON todo_item FOR EACH ROW
BEGIN
    UPDATE todo_sync_clock SET seq=seq+1 WHERE singleton=1;
    SET NEW.sync_seq=(SELECT seq FROM todo_sync_clock WHERE singleton=1);
    SET NEW.client_id=COALESCE(NEW.client_id,UUID());
END//
CREATE TRIGGER todo_seq_update BEFORE UPDATE ON todo_item FOR EACH ROW
BEGIN
    UPDATE todo_sync_clock SET seq=seq+1 WHERE singleton=1;
    SET NEW.sync_seq=(SELECT seq FROM todo_sync_clock WHERE singleton=1);
    SET NEW.client_id=OLD.client_id;
    IF NEW.sync_operation <=> OLD.sync_operation THEN SET NEW.sync_operation=NULL; END IF;
END//
DELIMITER ;
