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
 * 系统通知表
 *
 * @author codemark
 * @since 2026-09-10
 */
@Getter
@Setter
@TableName("notification")
@Schema(name = "Notification", description = "系统通知表")
public class Notification implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "主键ID")
    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    @Schema(description = "接收用户ID")
    @TableField("receiver_id")
    private Long receiverId;

    @Schema(description = "通知类型：1点赞 2评论 3系统")
    @TableField("type")
    private Byte type;

    @Schema(description = "通知内容")
    @TableField("content")
    private String content;

    @Schema(description = "关联业务ID")
    @TableField("related_id")
    private Long relatedId;

    @Schema(description = "是否已读：0否 1是")
    @TableField("is_read")
    private Byte isRead;

    @Schema(description = "创建时间")
    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    @TableField(value = "updated_at", fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
