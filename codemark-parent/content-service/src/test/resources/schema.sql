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
