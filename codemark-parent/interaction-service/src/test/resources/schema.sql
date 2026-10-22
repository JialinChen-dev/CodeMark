-- H2 测试库表结构（MODE=MySQL）。覆盖 Day19 / Day21 / Day22 / Day23 / Day24 涉及的表。
--
-- ⚠️ 列必须与生产 MySQL DDL 对齐（已用 SHOW CREATE TABLE 逐列核对）。
-- 少一列不会「看起来没关系」：MyBatis-Plus 的 insert 会把实体所有字段列进 SQL，
-- 于是少updated_at 就报 Column "updated_at" not found —— 一个 BadSqlGrammarException，
-- 而单测全绿（它 mock 了 mapper，根本不执行 SQL）。
--
-- ⚠️ 唯一索引不是"测试方便"，而是 Day21/23 正确性的地基：
--   content_like 的 uk_content_user(content_id, user_id) 是「同一用户不能重复点赞」
--   的唯一正确性来源。摘掉它，生产上重复点赞会入库两次、like_count 翻倍，
--   而测试全绿。所以这里必须和生产的 DDL 一致，测试才有意义。

CREATE TABLE IF NOT EXISTS content_like (
    id         BIGINT PRIMARY KEY,
    content_id BIGINT    NOT NULL,
    user_id    BIGINT    NOT NULL,
    created_at DATETIME,
    updated_at DATETIME,
    -- Day21 的地基：应用层的前置查询只是性能优化，正确性靠这条索引兜底。
    -- 冲突时 MySQL errno 1062 → Java DuplicateKeyException。
    CONSTRAINT uk_content_user UNIQUE (content_id, user_id)
);

-- 契约 3.2「我的点赞状态」按 user_id 过滤，联合索引 (content_id, user_id)
-- 的左前缀服务不了单列查询，故另给一条（与生产 DDL 保持一致）。
CREATE INDEX IF NOT EXISTS idx_user_id ON content_like (user_id);

CREATE TABLE IF NOT EXISTS danmaku (
    id         BIGINT PRIMARY KEY,
    content_id BIGINT         NOT NULL,
    user_id    BIGINT         NOT NULL,
    text       VARCHAR(64)    NOT NULL,
    play_time  DECIMAL(10, 2) NOT NULL,
    color      VARCHAR(16)    DEFAULT '#FFFFFF',
    mode       TINYINT        NOT NULL DEFAULT 1,
    created_at DATETIME,
    updated_at DATETIME
);

-- 契约 3.6 的区间查询靠它：(content_id, play_time) 联合索引。
-- ADR-018 决策 C 实测：无索引时分段收益从 4.4 倍掉到 3.2 倍 —— 索引与分段是正交的两个杠杆。
CREATE INDEX IF NOT EXISTS idx_content_play_time ON danmaku (content_id, play_time);


-- ---------------------------------------------------------------------------
-- Day22 评论
--
-- ⚠️ parent_id 是 NOT NULL DEFAULT 0，不是可空列。
--   「0 = 根评论」是哨兵值：可空的话判断根评论要写 parentId == null，
--   而唯一索引/分组时 NULL 的行为又会变一套（见下方 notification 的 actor_id）。
--   生产 DDL 本来就是 NOT NULL DEFAULT 0，这里保持一致。
--
-- ⚠️ reply_user_id 可空是对的：根评论没有"回复目标"。
--   但它不在任何唯一索引里，所以 NULL 不会造成去重失效。
CREATE TABLE IF NOT EXISTS content_comment (
    id            BIGINT PRIMARY KEY,
    content_id    BIGINT       NOT NULL,
    user_id       BIGINT       NOT NULL,
    parent_id     BIGINT       NOT NULL DEFAULT 0,
    reply_user_id BIGINT,
    content       VARCHAR(512) NOT NULL,
    status        TINYINT      NOT NULL DEFAULT 0,
    created_at    DATETIME,
    updated_at    DATETIME
);

-- 契约 3.3 评论列表：WHERE content_id = ? AND status = 0 ORDER BY created_at
CREATE INDEX IF NOT EXISTS idx_content_status_created ON content_comment (content_id, status, created_at);


-- ---------------------------------------------------------------------------
-- Day23 通知
--
-- ⚠️ actor_id 与 related_id 都是 NOT NULL DEFAULT 0，不是可空列。
--
--   这不是洁癖，是 Day23 唯一正确性来源的前提：
--   MySQL 唯一索引**不认为两个 NULL 互为重复**（NULL != NULL 恒成立）。
--   若 actor_id 可空，同一个人两次触发系统通知（actor_id 均为 NULL）
--   会插进两行，去重形同虚设 —— 而所有单测都绿，因为它们不碰真实索引。
--   同一个坑在 tag.deleted_at 上踩过一次。
--
--   哨兵值 0 的含义：actor_id=0 → 系统通知（无触发者）。
--   related_id=0 → 无关联业务（系统通知）。1/2/3 类型的通知 related_id 必非 0。
--
-- ⚠️ uk 的五列 = 业务上「同一件事」的定义，少一列会漏通知，多一列会刷屏。
--   对应症状：缺 actor_id → 「我先点赞占位，别人点赞我收不到」。
--   ⚠️ 第五列 biz_sub_id 是后补的：缺它 → 「同一个人对同一条内容的多条评论压成一条」，
--   话明明不同，被回复者却只收到第一条（前端跳转用的 related_id 仍然是 contentId）。
CREATE TABLE IF NOT EXISTS notification (
    id          BIGINT PRIMARY KEY,
    receiver_id BIGINT       NOT NULL,
    type        TINYINT      NOT NULL,
    content     VARCHAR(255) NOT NULL,
    related_id  BIGINT       NOT NULL DEFAULT 0,
    biz_sub_id  BIGINT       NOT NULL DEFAULT 0,
    actor_id    BIGINT       NOT NULL DEFAULT 0,
    is_read     TINYINT      NOT NULL DEFAULT 0,
    created_at  DATETIME,
    updated_at  DATETIME,
    CONSTRAINT uk_receiver_type_biz_actor UNIQUE (receiver_id, type, related_id, actor_id, biz_sub_id)
);

-- 契约 3.9 列表：receiver_id + is_read 过滤 + created_at 倒序
CREATE INDEX IF NOT EXISTS idx_receiver_read_created ON notification (receiver_id, is_read, created_at);

-- Day27 通知判重的前置查询（生产同构，见 db/day27-notification-dedup-mysql.sql）
--
-- ⚠️ 与生产的差异：生产用 content(64) 前缀索引，H2 这里用整列 ——
--   测试库里行数是两位数，前缀与否对结果没有任何影响，
--   而写整列能让「文案完全相同才判重」这条语义在测试里被真实覆盖。
--   差异是「测试不需要的」而非「忘了写的」。
--
-- ⚠️ 这条索引不是正确性来源：并发下前置查询仍会都查不到，
--   唯一性靠 uk_receiver_type_biz_actor 兜底。
CREATE INDEX IF NOT EXISTS idx_same_text_lookup
    ON notification (receiver_id, type, related_id, actor_id, content);


-- ---------------------------------------------------------------------------
-- Day24 审核审计
--
-- ⚠️ 审计写入与状态变更必须同一个事务，否则会出现
--   「状态改了但没有审计行」—— 事后无法解释这次改动。
--
-- ⚠️ id 是雪花 ID（应用生成），不是自增 —— DDL 里不能写 AUTO_INCREMENT。
--
-- ⚠️ from_status 与 to_status 都存：只存目标状态就看不出"从哪来的"，
--   而非法流转恰恰是排查的重点。
CREATE TABLE IF NOT EXISTS content_review_log (
    id          BIGINT PRIMARY KEY,
    content_id  BIGINT      NOT NULL,
    from_status TINYINT     NOT NULL,
    to_status   TINYINT     NOT NULL,
    reason      VARCHAR(512),
    operator_id BIGINT      NOT NULL DEFAULT 0,
    created_at  DATETIME
);

CREATE INDEX IF NOT EXISTS idx_content_id ON content_review_log (content_id);
CREATE INDEX IF NOT EXISTS idx_operator_id ON content_review_log (operator_id);
