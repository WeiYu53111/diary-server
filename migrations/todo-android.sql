-- 已有 todo_item 表的 MySQL 实例在部署新服务前执行一次。
ALTER TABLE todo_item
    ADD COLUMN category_label VARCHAR(50) NULL,
    ADD COLUMN tags_json JSON NULL;
