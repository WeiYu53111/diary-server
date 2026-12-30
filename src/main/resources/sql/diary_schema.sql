-- 创建数据库（如果不存在）
CREATE DATABASE IF NOT EXISTS diary_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE diary_db;

-- 创建日记表
CREATE TABLE IF NOT EXISTS diary (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    diary_id VARCHAR(64) NOT NULL COMMENT '日记唯一标识',
    open_id VARCHAR(64) NOT NULL COMMENT '用户OpenID',
    editor_content LONGTEXT COMMENT '日记内容（富文本）',
    create_time VARCHAR(32) COMMENT '创建时间',
    log_time VARCHAR(16) COMMENT '记录时间（日期）',
    log_week VARCHAR(16) COMMENT '记录星期',
    log_lunar VARCHAR(32) COMMENT '农历日期',
    address VARCHAR(255) COMMENT '地址位置',
    image_urls TEXT COMMENT '图片URL列表（JSON格式）',
    db_create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '数据库创建时间',
    db_update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '数据库更新时间',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除标识 0-未删除 1-已删除',
    INDEX idx_open_id (open_id),
    INDEX idx_diary_id (diary_id),
    INDEX idx_log_time (log_time),
    INDEX idx_deleted (deleted),
    INDEX idx_open_id_deleted (open_id, deleted),
    INDEX idx_open_id_log_time (open_id, log_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='日记表';

-- 创建待做事项表
CREATE TABLE IF NOT EXISTS todo_item (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键ID',
    open_id VARCHAR(64) NOT NULL COMMENT '用户OpenID',
    title VARCHAR(255) NOT NULL COMMENT '事项标题',
    description TEXT COMMENT '事项描述',
    category ENUM('PROJECT', 'HABIT') NOT NULL COMMENT '事项类别：PROJECT-项目，HABIT-习惯养成',
    category_label VARCHAR(50) NULL,
    tags_json JSON NULL,
    priority ENUM('LOW', 'MEDIUM', 'HIGH', 'URGENT') DEFAULT 'MEDIUM' COMMENT '优先级',
    status ENUM('PENDING', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED') DEFAULT 'PENDING' COMMENT '状态',
    due_date DATE COMMENT '截止日期',
    estimated_duration INT COMMENT '预计完成时长（分钟）',
    source_diary_ids TEXT COMMENT '来源日记ID列表（JSON格式）',
    ai_confidence DECIMAL(3,2) COMMENT 'AI分析置信度(0.00-1.00)',
    ai_analysis_result TEXT COMMENT 'AI分析详细结果（JSON格式）',
    created_date DATE NOT NULL COMMENT '创建日期',
    db_create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP COMMENT '数据库创建时间',
    db_update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '数据库更新时间',
    deleted TINYINT DEFAULT 0 COMMENT '逻辑删除标识 0-未删除 1-已删除',
    INDEX idx_open_id (open_id),
    INDEX idx_category (category),
    INDEX idx_status (status),
    INDEX idx_priority (priority),
    INDEX idx_due_date (due_date),
    INDEX idx_created_date (created_date),
    INDEX idx_open_id_deleted (open_id, deleted),
    planned_date DATE NULL,
    completed_at DATETIME NULL,
    source_type ENUM('MANUAL','DIARY','AI') NOT NULL DEFAULT 'MANUAL',
    ai_key CHAR(64) GENERATED ALWAYS AS (
        IF(source_type='AI' AND deleted=0,
           SHA2(CONCAT(source_diary_ids, ':', LOWER(TRIM(title))), 256), NULL)
    ) STORED,
    UNIQUE INDEX uq_todo_ai (open_id, ai_key),
    INDEX idx_todo_plan (open_id, deleted, planned_date, id),
    INDEX idx_todo_done (open_id, deleted, completed_at, id),
    INDEX idx_open_id_status (open_id, status),
    INDEX idx_open_id_category (open_id, category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='待做事项表';

CREATE TABLE IF NOT EXISTS diary_restore_log (
    task_id CHAR(36) PRIMARY KEY,
    open_id VARCHAR(64) NOT NULL,
    restored INT NOT NULL,
    photos INT NOT NULL,
    missing INT NOT NULL,
    finished_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_restore_owner (open_id,finished_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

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

-- Android devices. One code per device, consumed atomically during pairing.
CREATE TABLE IF NOT EXISTS android_device (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    owner VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    code_hash BINARY(32) UNIQUE,
    code_until DATETIME NOT NULL,
    token_hash BINARY(32) UNIQUE,
    valid_until DATETIME,
    revoked_at DATETIME,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;
