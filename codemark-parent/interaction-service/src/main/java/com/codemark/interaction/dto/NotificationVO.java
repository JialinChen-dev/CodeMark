package com.codemark.interaction.dto;

import com.codemark.common.feign.UserBriefVO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 通知视图对象（契约 3.9）。
 *
 * {@code sender} 必须是 {@code null} 而不是空对象 ——
 * 系统通知没有触发者，前端用它判断"这条有没有触发者"，
 * 空对象会让头像区渲染成一个空白方块
 */
@Data
@Schema(name = "Notification", description = "系统通知")
public class NotificationVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "通知ID")
    private Long id;

    @Schema(description = "通知类型：1点赞 2评论 3系统")
    private Integer type;

    @Schema(description = "通知文案，≤255 字符")
    private String content;

    @Schema(description = "关联业务ID（内容ID/评论ID），0=无关联")
    private Long relatedId;

    @Schema(description = "触发者 { id, nickname, avatar }；系统通知为 null")
    private UserBriefVO sender;

    @Schema(description = "是否已读：0未读 1已读")
    private Integer isRead;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;
}
