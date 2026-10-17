package com.codemark.content.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 内容审核审计行（Day24 L1，契约 4.2）：单独成表、追加写，不提供 update / delete（见
 * {@code ContentReviewLogMapper}）。
 * 为什么单独一张表：审核<b>发生过多少次</b>是问题的一部分，不是一次快照 ——
 * 存在 content 上只能记「最后一次是谁审的」，「昨天那条视频为什么从下架又变回已发布」这种问题就答不出来了。
 */
@Getter
@Setter
@ToString
@TableName("content_review_log")
public class ContentReviewLog implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.ASSIGN_ID)
    private Long id;

    /** 被审核的内容 id */
    @TableField("content_id")
    private Long contentId;

    /**
     * 变更<b>前</b>的状态（库里语义：0 待审 / 1 已发布 / 2 已下架）。
     *
     * <p>
     * ⚠️ 必须与 {@link #toStatus} 一起记、缺一不可：只记目标状态就看不出「从哪来的」，
     * 而<b>非法流转恰恰是排查的重点</b>。出了事要能回答
     * 「谁在什么时候把什么从什么改成什么」，四个字段缺一不可：
     * {@code contentId} 改的是哪条、from/to 从什么改成什么、
     * {@code operatorId} 谁改的（<b>不允许为 null</b>，见 Service 的取值校验）、
     * {@code reason} 为什么（通过时可为空）。
     * </p>
     *
     * <p>
     * 用 Byte 而不是 int：状态在 {@code ContentStatusMachine} 里是 byte 常量，
     * 换成 int 会在每个调用点多一次手工窄化。
     * </p>
     */
    @TableField("from_status")
    private Byte fromStatus;

    /** 变更<b>后</b>的状态（库里语义） */
    @TableField("to_status")
    private Byte toStatus;

    /**
     * 理由，长度按 trim 后 ≤255（对应 {@code notification.content} 的 varchar(255)）。
     *
     * <p>
     * 通过时可为 null；下架时<b>必填</b>（Service 校验）。
     * </p>
     */
    @TableField("reason")
    private String reason;

    /**
     * 操作人（管理员）id。
     *
     * <p>
     * ⚠️ 逻辑上不允许为 null：{@code UserContextInterceptor} 拿不到可信头就抛 401，
     * 而 Controller 也拒绝传 null。
     * 「这次改动是谁做的」答不出来，审计就失去意义。
     * </p>
     */
    @TableField("operator_id")
    private Long operatorId;

    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
