package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分片记账（api.md 2.9.2）：唯一索引 {@code uk_task_chunk(upload_id, chunk_index)} 是「同一片被重复/并发上传」的裁决者
 * —— 插入成功 = 首次，DuplicateKeyException = 已存在、捕获后当成功返回（Day11 标签去重同一思想：正确性由数据库兜底）。
 * 它<b>不防</b>重复写盘（写盘在记账之前，那环靠「随机 tmp 后缀 + ATOMIC_MOVE」保证）；
 * 进度也不从这张表数：记账与落盘无跨存储事务，磁盘上存在一个 .part 才是零延迟、不可能撒谎的进度，这张表清空了也能从磁盘目录完整重建。
 */
@Data
@TableName("chunk_part")
public class ChunkPart {

    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    private String uploadId;

    /** 从 0 开始；与磁盘上的文件名 {@code {chunkIndex}.part} 一一对应 */
    private Integer chunkIndex;

    /** 实际写入字节，用于审计「声明大小 vs 真实大小」 */
    private Long size;

    private LocalDateTime createdAt;
}
