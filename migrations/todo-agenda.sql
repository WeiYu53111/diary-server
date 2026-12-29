-- 已有数据库先完成 todo-android.sql，再执行本文件一次。新库使用 diary_schema.sql。
ALTER TABLE todo_item
    ADD COLUMN planned_date DATE NULL,
    ADD COLUMN completed_at DATETIME NULL,
    ADD COLUMN source_type ENUM('MANUAL','DIARY','AI') NOT NULL DEFAULT 'MANUAL',
    ADD COLUMN ai_key CHAR(64) GENERATED ALWAYS AS (
        IF(source_type='AI' AND deleted=0,
           SHA2(CONCAT(source_diary_ids, ':', LOWER(TRIM(title))), 256), NULL)
    ) STORED,
    ADD UNIQUE INDEX uq_todo_ai (open_id, ai_key),
    ADD INDEX idx_todo_plan (open_id, deleted, planned_date, id),
    ADD INDEX idx_todo_done (open_id, deleted, completed_at, id);
UPDATE todo_item SET planned_date = due_date WHERE due_date IS NOT NULL AND planned_date IS NULL;
-- 历史 AI 的来源可能是整周的日记，既不猜测单篇来源也不合并旧记录。
