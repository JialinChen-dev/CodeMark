package com.codemark.interaction.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;

/**
 * 弹幕表
 *
 * @author codemark
 * @since 2026-09-10
 */
@Getter
@Setter
@TableName("danmaku")
@Schema(name = "Danmaku", description = "弹幕表")
public class Danmaku implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "主键ID")
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    @Schema(description = "关联视频内容ID")
    @TableField("content_id")
    private Long contentId;

    @Schema(description = "发送用户ID")
    @TableField("user_id")
    private Long userId;

    @Schema(description = "弹幕内容")
    @TableField("text")
    private String text;

    @Schema(description = "出现时间点（秒）")
    @TableField("play_time")
    private BigDecimal playTime;

    @Schema(description = "弹幕颜色")
    @TableField("color")
    private String color;

    @Schema(description = "弹幕模式：1滚动 2顶部 3底部")
    @TableField("mode")
    private Byte mode;

    @Schema(description = "发送时间")
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
