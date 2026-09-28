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
