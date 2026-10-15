-- H2 测试库表结构（MODE=MySQL）。只建发布链路涉及的表，列与实体对齐；
-- 生产 MySQL 的 DDL 以 DBA 脚本为准，这里不追求 1:1（索引/字符集对业务行为测试无影响）。

CREATE TABLE IF NOT EXISTS content (
    id            BIGINT PRIMARY KEY,
    user_id       BIGINT       NOT NULL,
    title         VARCHAR(128) NOT NULL,
    type          TINYINT      NOT NULL,
    content_text  TEXT,
    cover_url     VARCHAR(255),
    status        TINYINT      NOT NULL DEFAULT 0,
    view_count    INT          NOT NULL DEFAULT 0,
    like_count    INT          NOT NULL DEFAULT 0,
    comment_count INT          NOT NULL DEFAULT 0,
    created_at    DATETIME,
    updated_at    DATETIME
);

CREATE TABLE IF NOT EXISTS tag (
    id         BIGINT PRIMARY KEY,
    tag_name   VARCHAR(32) NOT NULL,
    sort       INT,
    created_at DATETIME,
    updated_at DATETIME
);

CREATE TABLE IF NOT EXISTS content_tag_rel (
    id         BIGINT PRIMARY KEY,
    content_id BIGINT NOT NULL,
    tag_id     BIGINT NOT NULL,
    created_at DATETIME,
    updated_at DATETIME
);

-- 分片上传任务（api.md 2.9.2）。
-- status 是状态机的唯一真相：0 UPLOADING / 1 MERGING / 2 MERGED，
-- 流转必须走 `UPDATE ... WHERE upload_id=? AND status=?` 的 CAS，禁止先查后改。
CREATE TABLE IF NOT EXISTS chunk_task (
    id           BIGINT PRIMARY KEY,
    upload_id    VARCHAR(32)  NOT NULL,
    user_id      BIGINT       NOT NULL,
    file_name    VARCHAR(255) NOT NULL,
    file_size    BIGINT       NOT NULL,
    chunk_size   BIGINT       NOT NULL,
    total_chunks INT          NOT NULL,
    status       TINYINT      NOT NULL,
    url          VARCHAR(255),
    expire_at    DATETIME,
    created_at   DATETIME,
    updated_at   DATETIME,
    UNIQUE KEY uk_upload_id (upload_id)
);

-- 分片记账表。唯一索引是「同一片重复/并发上传」的裁决者 ——
-- 与 Day11 标签去重同一个思想：正确性由数据库兜底，应用层不做并发担保人。
CREATE TABLE IF NOT EXISTS chunk_part (
    id          BIGINT PRIMARY KEY,
    upload_id   VARCHAR(32) NOT NULL,
    chunk_index INT         NOT NULL,
    size        BIGINT      NOT NULL,
    created_at  DATETIME,
    UNIQUE KEY uk_task_chunk (upload_id, chunk_index)
);

CREATE TABLE IF NOT EXISTS video_meta (
    id         BIGINT PRIMARY KEY,
    content_id BIGINT NOT NULL,
    video_url  VARCHAR(255),
    duration   INT,
    file_size  BIGINT,
    resolution VARCHAR(32),
    created_at DATETIME,
    updated_at DATETIME
);

-- 审核审计表（Day24，契约 4.2）。结构与生产 DDL 一致：
-- interaction-service/src/main/resources/db/notification-admin-mysql.sql
--
-- ⚠️ reason 这里是 VARCHAR(512) 而生产也是 512，
-- 但 Service 的 REASON_MAX_LENGTH = 255（对齐 notification.content 的列宽）。
-- 两个上限不一致本身是有意的：审计存完整理由（作者申诉时要看到），
-- 通知发不出去时宁可丢通知也不能丢审核结果。详见 ContentReviewServiceImpl 注释。
CREATE TABLE IF NOT EXISTS content_review_log (
    id          BIGINT      NOT NULL,
    content_id  BIGINT      NOT NULL,
    from_status TINYINT     NOT NULL,
    to_status   TINYINT     NOT NULL,
    reason      VARCHAR(512),
    operator_id BIGINT      NOT NULL DEFAULT 0,
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
-- ⚠️ 故意**不建** idx_content_id / idx_operator_id：
-- H2 测试库里数据量是两条，索引不会带来任何收益，
-- 而生产建索引的理由（按内容查历史 / 按人查操作）在测试里验不到。
-- 测试 schema 与生产 DDL 的差异必须是「测试不需要的」，
-- 不能是「忘了写的」—— 后者会让某个只在生产暴露的性能问题在测试里隐形。
