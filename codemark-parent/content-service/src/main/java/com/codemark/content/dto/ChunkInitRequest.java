package com.codemark.content.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 2.9.2 初始化请求。字段清单就是白名单 —— 不接受契约里没写的任何参数。
 *
 * @param type        上传类型，目前只支持 video
 * @param fileName    原始文件名，仅用于校验扩展名与回显；服务端绝不拿它拼路径
 * @param fileSize    文件总字节。基本类型：漏传得 0 拦成 400；包装类型得 null 撞 NPE 成 500
 * @param chunkSize   单片字节，允许 1~10 MB。基本类型理由同 fileSize
 * @param totalChunks 必须等于 ceil(fileSize / chunkSize)：校验基准不能由客户端随口指定
 * @param fileMd5     整体 MD5，二期用于秒传与断点续传
 */
@Schema(name = "ChunkInitRequest", description = "分片上传初始化请求")
public record ChunkInitRequest(

        @Schema(description = "上传类型，目前只支持 video") String type,

        @Schema(description = "原始文件名，仅用于校验扩展名与回显；服务端绝不拿它拼路径") String fileName,

        @Schema(description = "文件总字节") long fileSize,

        @Schema(description = "单片字节，允许 1~10 MB") long chunkSize,

        @Schema(description = "分片总数，必须等于 ceil(fileSize / chunkSize)") int totalChunks,

        @Schema(description = "整体 MD5，二期用于秒传与断点续传") String fileMd5) {
}
