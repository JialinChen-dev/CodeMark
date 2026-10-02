package com.codemark.content.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 2.9.2 初始化请求。字段清单就是白名单 —— 不接受契约里没写的任何参数。
 *
 * <h3>为什么 fileSize / chunkSize 用基本类型而不是包装类型</h3>
 * <p>前端漏传时，包装类型会得到 {@code null}，接着在比较大小的地方 NPE，
 * 表现是 500；基本类型会得到 0，被「必须 &gt; 0」这条卫语句拦成 400。
 * <b>同样是调用方用错，400 说得清是谁的问题，500 说不清。</b></p>
 *
 * <h3>totalChunks 为什么要求等于 ceil(fileSize / chunkSize)</h3>
 * <p>它是合并阶段的校验基准，而校验基准不能由客户端随口指定：
 * 传一个偏小的 totalChunks，完整性校验就只校验前几片。</p>
 */
@Schema(name = "ChunkInitRequest", description = "分片上传初始化请求")
public record ChunkInitRequest(

        @Schema(description = "上传类型，目前只支持 video")
        String type,

        @Schema(description = "原始文件名，仅用于校验扩展名与回显；服务端绝不拿它拼路径")
        String fileName,

        @Schema(description = "文件总字节")
        long fileSize,

        @Schema(description = "单片字节，允许 1~10 MB")
        long chunkSize,

        @Schema(description = "分片总数，必须等于 ceil(fileSize / chunkSize)")
        int totalChunks,

        @Schema(description = "整体 MD5，二期用于秒传与断点续传")
        String fileMd5) {
}
