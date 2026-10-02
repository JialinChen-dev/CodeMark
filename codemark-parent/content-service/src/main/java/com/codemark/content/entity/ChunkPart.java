package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分片记账（api.md 2.9.2）。
 *
 * <h3>唯一索引 {@code uk_task_chunk(upload_id, chunk_index)} 是干什么的</h3>
 * <p>它是「同一片被重复 / 并发上传」的<b>裁决者</b>：插入成功 = 首次，
 * {@code DuplicateKeyException} = 已存在，捕获后当作成功返回。
 * 与 Day11 标签去重同一个思想 —— 正确性由数据库兜底，应用层不做并发担保人。</p>
 *
 * <h3>它不防什么（重要）</h3>
 * <p>它<b>不</b>防重复写盘：写盘在记账之前，并发的两片都会落盘。
 * 那一环靠「随机 tmp 后缀 + {@code ATOMIC_MOVE}」保证，且因为同一个文件
 * 的同序号分片内容必然相同，谁后覆盖都一样。</p>
 *
 * <h3>为什么进度不从这张表数</h3>
 * <p>记账和落盘是两个存储，没有任何事务能跨越它们 —— 记了但没落盘是可能的。
 * 而磁盘上存在一个 {@code .part} 就一定是完整的一片，所以
 * {@code Files.list(chunkDir)} 才是零延迟、不可能撒谎的进度。
 * 这张表清空了也能从磁盘目录完整重建。</p>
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
