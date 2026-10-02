package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 分片上传任务（api.md 2.9.2）。
 *
 * <h3>服务端自己记账，不信客户端</h3>
 * <p>{@code fileSize} 与 {@code totalChunks} 全部在 init 时落库，merge 只接受
 * {@code uploadId}。若改成由 merge 传这两个值，攻击者传 {@code totalChunks=1}
 * 就能让「完整性校验」只校验一片就放行，整条防线被一句话绕过。</p>
 *
 * <h3>为什么不是「任务 + 分片明细」一张表</h3>
 * <p>分片进度的真相来源是<b>磁盘目录</b>（{@code ATOMIC_MOVE} 保证「存在即完整」），
 * 这张表只记任务级的状态与最终结果。分片明细那张 {@code chunk_part} 只用于审计
 * 与查询加速，即使清空也能从磁盘目录重建 —— 见 {@code ChunkPart} 的 Javadoc。</p>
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
