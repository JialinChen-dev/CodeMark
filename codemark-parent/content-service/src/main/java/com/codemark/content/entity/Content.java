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
 * 内容主表
 * </p>
 *
 * @author codemark
 * @since 2026-09-10
 */
@Getter
@Setter
@TableName("content")
@Schema(name = "Content", description = "内容主表")
public class Content implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "主键ID")
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    @Schema(description = "发布者用户ID")
    @TableField("user_id")
    private Long userId;

    @Schema(description = "内容标题")
    @TableField("title")
    private String title;

    @Schema(description = "内容类型：1图文 2视频")
    @TableField("type")
    private Byte type;

    @Schema(description = "图文正文/视频简介")
    @TableField("content_text")
    private String contentText;

    @Schema(description = "封面图地址")
    @TableField("cover_url")
    private String coverUrl;

    @Schema(description = "状态：0待审核 1已发布 2下架")
    @TableField("status")
    private Byte status;

    @Schema(description = "浏览量")
    @TableField("view_count")
    private Integer viewCount;

    @Schema(description = "点赞数（冗余）")
    @TableField("like_count")
    private Integer likeCount;

    @Schema(description = "评论数（冗余）")
    @TableField("comment_count")
    private Integer commentCount;

    @Schema(description = "创建时间")
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
