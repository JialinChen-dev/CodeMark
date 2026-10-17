package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分片上传任务（api.md 2.9.2）。
 * 与分片明细 {@code chunk_part} 分两张表是刻意的：分片进度的真相来源是磁盘目录（ATOMIC_MOVE 保证「存在即完整」），
 * 本表只记任务级状态与最终结果；chunk_part 仅用于审计与查询加速、清空也能从磁盘重建（见 {@code ChunkPart} 的
 * Javadoc）。
 */
@Data
@TableName("chunk_task")
public class ChunkTask {

    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** 32 位小写 hex，由服务端生成；同时是分片目录名，所以它必须是白名单字符集 */
    private String uploadId;

    /** 归属用户。跨用户访问返回 2009（404 语义）而不是 403 */
    private Long userId;

    /** 原始文件名，仅用于回显与扩展名校验，绝不参与路径拼接 */
    private String fileName;

    /** 客户端声明的总字节；合并后必须与实际写入字节相等 */
    private Long fileSize;

    private Long chunkSize;

    /**
     * init 时落库、merge 不接受客户端传值 —— 服务端自己记账，不信客户端：
     * 若由 merge 传值，攻击者传 {@code totalChunks=1} 就能让「完整性校验」只校验一片就放行，
     * 整条防线被一句话绕过。
     */
    private Integer totalChunks;

    /** {@link ChunkStatus} 的 code */
    private Integer status;

    /** 合并成功后回填；幂等分支直接返回它 */
    private String url;

    /** 24h 未合并则由清理任务回收 */
    private LocalDateTime expireAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
