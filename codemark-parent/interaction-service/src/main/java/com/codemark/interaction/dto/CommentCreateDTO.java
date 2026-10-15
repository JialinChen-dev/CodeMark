package com.codemark.interaction.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;
import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serializable;

/**
 * 发表评论的请求体（契约 3.4）。
 *
 * <p>{@code parentId} 与 {@code replyUserId} 是 {@code Long} 且都可空：
 * <ul>
 *   <li>{@code parentId} 为 null 或 0 → 建根评论</li>
 *   <li>{@code parentId} 有值 → 回复，由 Service 做归一化（见 ContentCommentServiceImpl）</li>
 * </ul>
 * <b>不在这里收 {@code replyUserId}</b> —— 它必须由服务端根据 parentId 查出来。
 * 理由：客户端传来的「我要回复谁」不可信。用户点的是某条评论的回复按钮，
 * 真实被回复者是那条评论的作者；而「这条评论的作者是谁」只有服务端知道。
 * 采信客户端会导致「@ 错人」或「伪造被回复者」。
 */
@Data
@Builder
@Schema(name = "CommentCreateDTO", description = "发表评论请求体")
public class CommentCreateDTO implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotNull(message = "内容ID不能为空")
    @Schema(description = "内容ID")
    private Long contentId;

    @NotBlank(message = "评论内容不能为空")
    @Size(max = 512, message = "评论内容不能超过512字符")
    @Schema(description = "评论正文，1–512 字符")
    private String content;

    @Schema(description = "父评论ID，不传或传0 = 根评论")
    private Long parentId;

    @Schema(description = "回复目标用户ID（服务端会按 parentId 重算，此字段仅作兼容）")
    private Long replyUserId;
}
