package com.codemark.content.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 2.9.2 初始化响应。字段名与顺序照抄契约，一个字都不能差 ——
 * 前端按契约取值，后端改名没有任何收益，只有联调时才发现的 bug。
 */
@Data
@Schema(name = "ChunkInitVO", description = "分片上传初始化结果")
public class ChunkInitVO {

    /** 32 位小写 hex；后两步都带它 */
    @Schema(description = "上传任务 ID")
    private String uploadId;

    /** false = 秒传命中，直接用 url，不用传分片（二期） */
    @Schema(description = "是否需要真正上传分片")
    private boolean needUpload;

    /** 断点续传时前端跳过这些序号 */
    @Schema(description = "服务端已收到的分片序号")
    private List<Integer> uploadedIndexes;

    /** 仅秒传命中时有值 */
    @Schema(description = "秒传命中时的文件访问路径")
    private String url;

    /** 24h 未合并则任务过期 */
    @Schema(description = "任务过期时间")
    private String expireAt;

    public static ChunkInitVO of(String uploadId, List<Integer> uploadedIndexes, String expireAt) {
        ChunkInitVO vo = new ChunkInitVO();
        vo.setUploadId(uploadId);
        vo.setNeedUpload(true);
        vo.setUploadedIndexes(uploadedIndexes);
        vo.setUrl(null);
        vo.setExpireAt(expireAt);
        return vo;
    }
}
