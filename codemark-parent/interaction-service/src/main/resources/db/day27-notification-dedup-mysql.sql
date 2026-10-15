-- Day27：通知判重的前置查询索引（可重复执行）
--
-- 为什么需要它：
--   唯一索引 uk_receiver_type_biz_actor 只有 4 列，不含 content。
--   而评论通知的 related_id 按契约必须填 contentId（前端拿它跳内容详情页），
--   于是「同一个人对同一条内容连发三条评论」在唯一索引看来是同一件事。
--   补上 content 后，「说了同样的话」被提前挡掉，不必每次都靠
--   插入撞唯一索引才发现重复（构造异常 + 回滚的代价高得多）。
--
-- 为什么 content 放在最后：
--   前四列与唯一索引完全一致，等于在唯一索引后面「挂」一段，
--   查询能复用 uk_receiver_type_biz_actor 的前缀，而不是另起一条全表扫描。
--
-- ⚠️ 这条索引只服务于「减少无谓冲突」，**不是正确性来源**：
--   并发下前置查询仍然可能都查不到、都往下走，
--   真正的唯一性靠唯一索引兜底（应用层 catch DuplicateKeyException）。

SET @idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'notification'
      AND INDEX_NAME = 'idx_same_text_lookup'
);

SET @sql := IF(@idx_exists > 0,
    'SELECT 1',
    'CREATE INDEX idx_same_text_lookup
        ON notification (receiver_id, type, related_id, actor_id, content(64))');

PREPARE stmt FROM @sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
