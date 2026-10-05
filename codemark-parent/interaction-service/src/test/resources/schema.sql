-- H2 测试库表结构（MODE=MySQL）。只建 Day19/Day21 涉及的表。
--
-- ⚠️ 列必须与生产 MySQL DDL 对齐（已用 SHOW CREATE TABLE 逐列核对）。
-- 少一列不会「看起来没关系」：MyBatis-Plus 的 insert 会把实体所有字段列进 SQL，
-- 于是少updated_at 就报 Column "updated_at" not found —— 一个 BadSqlGrammarException，
-- 而单测全绿（它 mock 了 mapper，根本不执行 SQL）。
--
-- ⚠️ 唯一索引不是"测试方便"，而是 Day21 正确性的地基：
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