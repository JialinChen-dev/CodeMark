-- ============================================================================
-- 分片上传（api.md 2.9.2）生产建表脚本
-- ----------------------------------------------------------------------------
-- 为什么单独一份：src/test/resources/schema.sql 是 **H2 方言**，只给单测用
-- （H2 跑在内存里，每次重建）。真机 / 生产的 MySQL 一直没有对应的 DDL ——
-- 结果是单测全绿、真机第一次调 init 就报
--   Table 'content_db.chunk_task' doesn't exist。
--
-- 执行：本机 `mysql -uroot -p content_db < chunk-upload-mysql.sql`，
-- 或用任意客户端执行。已在本机 MySQL 5.6.26 上验证。
--
-- ⚠️ 幂等：全部 CREATE TABLE IF NOT EXISTS，可以重复执行。
--    但它**不会**给已存在的表补列 —— 后续加字段需要写 ALTER，见文件末尾。
-- ============================================================================

-- ---------------------------------------------------------------------------
-- 分片上传任务
--
-- 主键 id 是雪花 ID（19 位 Long），**由应用生成**（IdType.ASSIGN_ID），
-- 不是自增 —— 所以它只是普通 NOT NULL 列，DDL 里不能写 AUTO_INCREMENT。
--
-- status 取值（写进注释而不是 CHECK 约束：MySQL 5.6 会忽略 CHECK，
-- 写了却以为有约束保护是更危险的状态）：
--   0 = UPLOADING 收片中
--   1 = MERGING   已抢占合并（CAS 的中间态，只由 0 变来）
--   2 = MERGED    已合并，url 已回填
--
-- expire_at 进唯一 CAS 之外还建了索引：24h 过期清理任务要全表扫它，
-- 没有索引就是定时任务自己把库扫慢。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chunk_task (
    id           BIGINT       NOT NULL,
    upload_id    VARCHAR(32)  NOT NULL COMMENT '服务端生成的 32 位 hex，见 safeId 白名单',
    user_id      BIGINT       NOT NULL COMMENT '归属用户，跨用户按 2009 处理',
    file_name    VARCHAR(255) NOT NULL COMMENT '原始文件名，仅用于展示与日志',
    file_size    BIGINT       NOT NULL COMMENT 'init 时声明的总字节数，合并后按它校验',
    chunk_size   BIGINT       NOT NULL,
    total_chunks INT          NOT NULL,
    status       TINYINT      NOT NULL COMMENT '0 收片中 / 1 合并中 / 2 已合并',
    url          VARCHAR(255) NULL     COMMENT '合并后的媒体地址，仅 status=2 时有值',
    expire_at    DATETIME     NULL     COMMENT '过期即视为不存在（selectByUploadId 写在 WHERE 里）',
    created_at   DATETIME     NULL,
    updated_at   DATETIME     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_chunk_task_upload_id (upload_id),
    KEY idx_chunk_task_expire_at (expire_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '分片上传任务';

-- ---------------------------------------------------------------------------
-- 分片记账
--
-- ⚠️ 这张表**不是**进度的真相来源 —— 真相是磁盘上的分片目录
-- （ATOMIC_MOVE 保证「存在 .part ⇒ 完整一片」）。它只用于查询加速与审计，
-- 可以异步写、允许失败、清空了也能从磁盘目录重建。
--
-- 唯一索引 (upload_id, chunk_index) 是「同一片重复/并发上传」的裁决者，
-- 与 Day11 标签去重同一个思想：正确性由数据库兜底，
-- 应用层不做并发正确性的担保人。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chunk_part (
    id          BIGINT      NOT NULL,
    upload_id   VARCHAR(32) NOT NULL,
    chunk_index INT         NOT NULL,
    size        BIGINT      NOT NULL COMMENT '这一片的字节数，仅审计用',
    created_at  DATETIME    NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_chunk_part_task_chunk (upload_id, chunk_index)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COMMENT = '分片上传记账（查询加速与审计用，非进度真相）';

-- ============================================================================
-- 后续加字段的写法（MySQL 5.6 没有 ADD COLUMN IF NOT EXISTS，别指望幂等）
--
-- ALTER TABLE chunk_task
--     ADD COLUMN md5 CHAR(32) NULL COMMENT '文件 MD5，秒传二期用' AFTER url;
--
-- 契约 2.9.2 里已约定但**尚未实现**的两件事，列在这里备查：
--   1. fileMd5 秒传：init 请求与响应各加一个字段，需要上面那个 md5 列 +
--      一个 (md5) 唯一索引。
--   2. 24h 过期清理：定时任务扫 idx_chunk_task_expire_at，删任务 + 删分片目录。
-- ============================================================================
