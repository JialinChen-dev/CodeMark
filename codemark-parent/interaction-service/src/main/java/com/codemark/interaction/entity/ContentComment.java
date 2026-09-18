package com.codemark.interaction.entity;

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
 * 评论表
 *
 * @author codemark
 * @since 2026-09-10
 */
@Getter
@Setter
@TableName("content_comment")
@Schema(name = "ContentComment", description = "评论表")
public class ContentComment implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "主键ID")
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    @Schema(description = "内容ID")
    @TableField("content_id")
    private Long contentId;

    @Schema(description = "评论用户ID")
    @TableField("user_id")
    private Long userId;

    @Schema(description = "父评论ID，0为根评论")
    @TableField("parent_id")
    private Long parentId;

    @Schema(description = "回复目标用户ID")
    @TableField("reply_user_id")
    private Long replyUserId;

    @Schema(description = "评论内容")
    @TableField("content")
    private String content;

    @Schema(description = "状态：0正常 1删除（逻辑删除）")
    @TableField("status")
    private Byte status;

    @Schema(description = "创建时间")
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
