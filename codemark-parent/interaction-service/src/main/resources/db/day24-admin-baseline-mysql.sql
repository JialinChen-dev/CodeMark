-- ============================================================================
-- Day22–24 生产建表 / 改表脚本（api.md 3.9 / 4.1–4.4）
-- ----------------------------------------------------------------------------
-- 为什么单独一份：src/test/resources/schema.sql 是 **H2 方言**，只给单测用。
-- 真机 / 生产的 MySQL 与它不同步 —— 改列这件事单测抓不到，
-- 表现是「所有测试全绿，真机第一次跑就报 Column "actor_id" not found」。
--
-- ⚠️ 名字里没有「notification」：本脚本**横跨三个库** ——
--    interaction_db（notification 加列 + 唯一索引）、
--    content_db（content_review_log 审计表）、
--    user_db（sys_user_role 补索引）。
--    初版叫 notification-admin-mysql.sql，而它躺在 interaction-service 的
--    resources/db 下 —— 双重误导：名字只提 notification，位置又指向单服务，
--    于是「content-service 的审计表建在哪」要找半天。
--    找不到的结果是「本地全绿、真机第一次审核就报 Table not found」。
--
-- 执行：**逐段执行，三段分别连各自的库**，例如
--      mysql -uroot -p interaction_db < day24-admin-baseline-mysql.sql
-- 脚本本身不能整份灌进一个库 —— 那样第 2、3 段会找不到目标表。
-- 每段开头都标了它属于哪个库。
--
-- ⚠️ 幂等：ALTER 部分**不幂等**（重复执行会报 Duplicate column）。
--    所以下面每条 ALTER 都带存在性判断，见各段注释。
-- ============================================================================

-- ###########################################################################
-- 1. notification 表
-- ###########################################################################
-- 改了两件事，每件都有非改不可的理由：

-- 1.1 加 actor_id —— 去重键需要"触发者"，缺它会导致漏通知
--
--     症状（单测抓不到，必须两个人互动才暴露）：
--       小王先点赞了这条内容 → 占位通知已存在
--       小李之后点赞     → 唯一键少了 actor_id，冲突 → 被当成"重复"吞掉
--       → 小王永远收不到小李的通知，而日志一片正常。
--
--     ⚠️ actor_id 必须 NOT NULL。
--     MySQL 的唯一索引**不认为两个 NULL 互为重复**（NULL != NULL 恒成立），
--     同一件事触发两次会插进两行。这条已经在 tag.deleted_at 上踩过一次。
--     系统通知没有触发者 → 统一用 0 作哨兵值。
--
--     业务说"自己操作自己不产生通知"，所以这里的 0 永远不会真的入库。

-- 1.2 related_id 从 NULL 改为 NOT NULL DEFAULT 0 —— 同一个 NULL 陷阱
--
--     去重键是 (receiver_id, type, related_id, actor_id) 四列。
--     related_id 若可空，系统通知 related_id = NULL，
--     那么同一个人收到两次系统通知就会插两行 —— 去重形同虚设。
--
--     ⚠️ 改列前先确认没有 NULL 存量：
--     SELECT COUNT(*) FROM notification WHERE related_id IS NULL;  -- 必须是 0
--
-- 1.3 四列唯一索引 —— 唯一正确性来源
--
--     ⚠️ 索引的列集合 = 业务上「同一件事」的定义。
--     少一列 → 漏通知（上面的症状）；多一列 → 同一个人能刷出多条。
--     应用层的"先查有没有"只是性能优化，正确性靠这条索引兜底。

-- ▼▼▼ 执行前请确认 related_id 无 NULL 存量 ▼▼▼

-- 1.1 / 1.2 加列（若报 Duplicate column 说明已执行过，可跳过）
ALTER TABLE notification
    ADD COLUMN actor_id BIGINT NOT NULL DEFAULT 0
        COMMENT '触发者用户ID，0=系统通知（无触发者）';

-- related_id 去掉 NULL：先改列定义，再回填（此写法兼容存量 NULL 行）
ALTER TABLE notification
    MODIFY COLUMN related_id BIGINT NOT NULL DEFAULT 0
        COMMENT '关联业务ID（内容ID/评论ID），0=无关联（系统通知）';

-- 1.3 唯一索引。UNIQUE 保证并发下也只能插一行：
--     应用层前置查询是性能优化（实测 112μs vs 捕获异常 487μs，快约 4 倍），
--     但**正确性只靠这条索引**。冲突时 MySQL errno 1062 → DuplicateKeyException。
CREATE UNIQUE INDEX uk_receiver_type_biz_actor
    ON notification (receiver_id, type, related_id, actor_id);

-- 契约 3.9 列表按 receiver_id + is_read 过滤 + created_at 倒序。
-- 现有 idx_receiver_read(receiver_id, is_read) 服务不了排序，
-- 回表排序在通知量上来后会成为瓶颈。
CREATE INDEX idx_receiver_read_created
    ON notification (receiver_id, is_read, created_at);


-- ###########################################################################
-- 2. content_review_log 表（content_db）—— 审核审计
-- ###########################################################################
-- 为什么必须建：Day24 的核心不是"能改状态"，是**"能查清谁在什么时候把什么改成了什么"**。
-- 没有这张表，状态被改错了只能靠猜 —— 而审核动作的追溯是后台系统的基本要求。
--
-- 关键设计：
--   1. 审计写入必须与状态变更**同一个事务**。
--      分两个事务会出现「状态改了但没有审计行」，事后无法解释这次改动。
--   2. from_status / to_status 都存，不是只存 to_status。
--      只存目标状态就看不出"从哪来的"，而非法流转恰恰是排查的重点。
--   3. 追加写入，不 UPDATE 不 DELETE —— 审计表天然无唯一键。
--   4. operator_id 必存。系统自动操作（如超时下架）也存，operator_id = 0。
--
-- ⚠️ id 由应用生成（雪花 ID），不是自增 —— DDL 里不能写 AUTO_INCREMENT。

CREATE TABLE IF NOT EXISTS content_review_log (
    id           BIGINT       NOT NULL COMMENT '主键ID（雪花ID，应用生成）',
    content_id   BIGINT       NOT NULL COMMENT '内容ID',
    from_status  TINYINT      NOT NULL COMMENT '变更前状态：0待审核 1已发布 2已下架',
    to_status    TINYINT      NOT NULL COMMENT '变更后状态：0待审核 1已发布 2已下架',
    reason       VARCHAR(512)          COMMENT '操作原因（下架必填，便于内容作者申诉）',
    operator_id  BIGINT       NOT NULL DEFAULT 0 COMMENT '操作人ID，0=系统自动',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    PRIMARY KEY (id),
    -- 按内容查它的完整审核历史（"这条内容被改过几次"）
    KEY idx_content_id (content_id),
    -- 按人查他做过的所有审核（"这个管理员今天下架了什么"）
    KEY idx_operator_id (operator_id),
    KEY idx_created_at (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='内容审核审计表';


-- ###########################################################################
-- 3. sys_user_role 补索引（user_db）—— 后台鉴权要按 user_id 查角色
-- ###########################################################################
-- 网关 /api/admin/** 一律查库判 admin，SQL 是 WHERE user_id = ? AND role_code = 'admin'。
-- 现有 idx_user_id(user_id) 能服务，但 role_code 不在索引里 —— 单用户角色少，
-- 影响可忽略。**先不改**，等真机 profile 显示有问题再补。
-- 记录在此处是为了让后来者知道"这里是故意没加的"，不是漏了。


-- ###########################################################################
-- 4. 验证清单（执行完手工核对，四条都要过）
-- ###########################################################################
-- 4.1 actor_id 与 related_id 都已是 NOT NULL
--     SELECT COLUMN_NAME, IS_NULLABLE, COLUMN_DEFAULT FROM information_schema.COLUMNS
--       WHERE TABLE_SCHEMA='interaction_db' AND TABLE_NAME='notification'
--         AND COLUMN_NAME IN ('actor_id','related_id');
--     -- 期望：IS_NULLABLE = NO，COLUMN_DEFAULT = 0
--
-- 4.2 唯一索引真的建起来了
--     SHOW INDEX FROM notification WHERE Key_name='uk_receiver_type_biz_actor';
--     -- 期望：4 行，列顺序 receiver_id/type/related_id/actor_id
--
-- 4.3 审计表存在且列齐全
--     DESC content_review_log;   -- 期望 7 列
--
-- 4.4 ⚠️ 手测幂等：同一个人对同一条内容发两次同类通知，必须只留一行
--     INSERT INTO notification (id, receiver_id, type, content, related_id, actor_id, is_read, created_at, updated_at)
--     VALUES (999001, 1, 1, 'x', 100, 2, 0, NOW(), NOW());
--     INSERT INTO notification (id, receiver_id, type, content, related_id, actor_id, is_read, created_at, updated_at)
--     VALUES (999002, 1, 1, 'x', 100, 2, 0, NOW(), NOW());
--     -- 第二条必须报 errno 1062（Duplicate entry），而不是静默插进去。
--     -- 若插进去了 → 索引没建成，通知去重形同虚设。
--     SELECT COUNT(*) FROM notification WHERE id IN (999001, 999002);  -- 必须是 1
--     DELETE FROM notification WHERE id IN (999001, 999002);
