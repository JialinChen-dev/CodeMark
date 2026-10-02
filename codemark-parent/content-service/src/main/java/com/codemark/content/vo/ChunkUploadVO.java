package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 2.9.2 单片上传响应。
 *
 * <p>{@code received} 是<b>磁盘上真实存在的分片数</b>，不是数据库里的记账条数 ——
 * 记账可以补，磁盘上的 {@code .part} 不可能凭空出现。前端拿它显示进度，
 * 重复传同一片时它不会重复增长。</p>
 */
@Data
@Schema(name = "ChunkUploadVO", description = "分片上传结果")
public class ChunkUploadVO {

    @Schema(description = "上传任务 ID")
    private String uploadId;

    @Schema(description = "本次上传的分片序号")
    private int chunkIndex;

    @Schema(description = "服务端已收到的分片数")
    private int received;

    public static ChunkUploadVO of(String uploadId, int chunkIndex, int received) {
        ChunkUploadVO vo = new ChunkUploadVO();
        vo.setUploadId(uploadId);
        vo.setChunkIndex(chunkIndex);
        vo.setReceived(received);
        return vo;
    }
}
