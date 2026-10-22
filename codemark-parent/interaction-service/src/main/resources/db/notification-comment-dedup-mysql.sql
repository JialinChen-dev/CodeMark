-- 通知去重键补第五列 biz_sub_id（评论 ID）—— 可重复执行
--
-- 修的问题：唯一索引原为 4 列 (receiver_id, type, related_id, actor_id)，
--   不含「具体哪条评论」。而评论通知的 related_id 按契约必须填 contentId
--   （前端拿它跳内容详情页），于是「同一个人对同一条内容的多条评论」
--   在索引看来是同一件事，只留第一条 —— 话明明不同，被回复者却收不到后几条。
--
--   day27 那条 idx_same_text_lookup 只把前置判重变快，**没有放宽唯一性**：
--   应用层放行、索引拦下，两层口径不一致，这就是漏通知的成因。
--
-- 改法：related_id 只负责跳转，去重粒度交给 biz_sub_id
--   （评论通知填 commentId，点赞/审核/系统通知恒 0）。
--   对非评论类型，biz_sub_id 恒为 0，四列语义与迁移前完全一致。

-- 1) 加列
SET @col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'notification'
      AND COLUMN_NAME = 'biz_sub_id'
);

SET @sql := IF(@col_exists > 0,
    'SELECT 1',
    'ALTER TABLE notification ADD COLUMN biz_sub_id BIGINT NOT NULL DEFAULT 0 AFTER related_id');

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2) 重建唯一索引（0 列 = 不存在 → 直接建；4 列 = 旧版 → 先删后建；5 列 = 已是新版 → 跳过）
SET @uk_cols := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'notification'
      AND INDEX_NAME = 'uk_receiver_type_biz_actor'
);

SET @sql := IF(@uk_cols = 5,
    'SELECT 1',
    IF(@uk_cols = 0,
        'ALTER TABLE notification ADD UNIQUE INDEX uk_receiver_type_biz_actor
            (receiver_id, type, related_id, actor_id, biz_sub_id)',
        'ALTER TABLE notification DROP INDEX uk_receiver_type_biz_actor,
            ADD UNIQUE INDEX uk_receiver_type_biz_actor
            (receiver_id, type, related_id, actor_id, biz_sub_id)'));

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
