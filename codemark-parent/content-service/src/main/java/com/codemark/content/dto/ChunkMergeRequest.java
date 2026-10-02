package com.codemark.content.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 2.9.2 合并请求。
 *
 * <h3>为什么只有一个 uploadId</h3>
 * <p>合并需要的一切（fileSize、totalChunks、归属用户）都在 init 时落库了。
 * 若让客户端再传一份 {@code totalChunks} / {@code fileSize}，等于把校验基准
 * 交回给客户端：传 {@code totalChunks=1} 就能让完整性校验只校验一片就放行。
 * 服务端那份账必须是唯一真相来源。</p>
 */
@Schema(name = "ChunkMergeRequest", description = "分片合并请求")
public record ChunkMergeRequest(

        @Schema(description = "init 返回的上传任务 ID，32 位小写 hex")
        String uploadId) {
}
