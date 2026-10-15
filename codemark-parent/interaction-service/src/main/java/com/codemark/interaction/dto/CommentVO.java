package com.codemark.interaction.dto;

import com.codemark.common.feign.UserBriefVO;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 评论视图对象（契约 3.3 / 3.4）。
 *
 * <p>与实体的三处差异，每处都有原因：</p>
 * <ul>
 *   <li>{@code replies} —— 实体没有这一列，它是内存组装出来的。
 *       <b>永不为 null</b>：没有回复时给空列表，null 会让前端 v-for 抛 TypeError，
 *       整个评论区白屏。</li>
 *   <li>{@code user} / {@code replyUserNickname} —— 内联用户信息。
 *       user_db 与 interaction_db 分库，SQL JOIN 不可行，只能走 Feign 批量取。
 *       内联是为了让前端少一次请求（契约 3.3 前瞻设计）。</li>
 *   <li>{@code replyCount} —— 只有根评论有意义（回复的回复数是 0 或无意义）。</li>
 * </ul>
 */
@Data
@Schema(name = "Comment", description = "评论")
public class CommentVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "评论ID")
    private Long id;

    @Schema(description = "所属内容ID")
    private Long contentId;

    @Schema(description = "父评论ID，0 为根")
    private Long parentId;

    @Schema(description = "回复目标用户ID")
    private Long replyUserId;

    @Schema(description = "回复目标昵称（内联，避免二次请求）")
    private String replyUserNickname;

    @Schema(description = "评论内容")
    private String content;

    @Schema(description = "评论者 { id, nickname, avatar }，永不为 null")
    private UserBriefVO user;

    @Schema(description = "该根评论下的回复总数")
    private Integer replyCount;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    /**
     * 该根评论下的回复。<b>永不为 null</b>，没有回复时是空列表。
     *
     * <p>只对根评论有意义；回复行自身不嵌套 replies（最多两层）。</p>
     */
    @Schema(description = "回复列表，永不为 null")
    private List<CommentVO> replies;
}
