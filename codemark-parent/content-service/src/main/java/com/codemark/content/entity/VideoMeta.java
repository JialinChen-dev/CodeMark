package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.io.Serializable;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/**
 * <p>
 * 视频元数据表
 * </p>
 *
 * @author codemark
 * @since 2026-09-10
 */
@Getter
@Setter
@TableName("video_meta")
@Schema(name = "VideoMeta", description = "视频元数据表")
public class VideoMeta implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "主键ID")
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    @Schema(description = "关联内容ID")
    @TableField("content_id")
    private Long contentId;

    @Schema(description = "视频文件地址")
    @TableField("video_url")
    private String videoUrl;

    @Schema(description = "视频时长（秒）")
    @TableField("duration")
    private Integer duration;

    @Schema(description = "文件大小（字节）")
    @TableField("file_size")
    private Long fileSize;

    @Schema(description = "分辨率，如1080p")
    @TableField("resolution")
    private String resolution;

    @Schema(description = "创建时间")
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
