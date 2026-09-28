package com.codemark.content.vo;

import com.codemark.content.entity.VideoMeta;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 视频元数据（契约 api.md 2.3 的 {@code video} 对象），仅 type=2 存在。
 */
@Data
@Schema(name = "VideoMetaVO", description = "视频元数据")
public class VideoMetaVO {

    @Schema(description = "视频文件地址")
    private String videoUrl;

    @Schema(description = "时长（秒）")
    private Integer duration;

    @Schema(description = "分辨率，如 1080p")
    private String resolution;

    @Schema(description = "文件大小（字节）")
    private Integer fileSize;

    public static VideoMetaVO from(VideoMeta meta) {
        VideoMetaVO vo = new VideoMetaVO();
        vo.setVideoUrl(meta.getVideoUrl());
        vo.setDuration(meta.getDuration());
        vo.setResolution(meta.getResolution());
        // 契约 2.3 定 fileSize 为 int：实体里的 Long 会被 JacksonConfig 全局序列化成字符串，
        // 而 MVP 上传上限 < 2GB，int 足够。真超过 int 上限就炸出来（Math.toIntExact），
        // 不静默截断成负数
        vo.setFileSize(meta.getFileSize() == null ? null : Math.toIntExact(meta.getFileSize()));
        return vo;
    }
}
