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
 * 内容审核审计行（Day24 L1，契约 4.2）。
 *
 * <h3>为什么单独一张表而不是在 content 上加几个字段</h3>
 * <p>审核<b>发生过多少次</b>是问题的一部分，不是一次快照。
 * 存在 content 上只能记「最后一次是谁审的、为什么」，
 * 而「昨天那条视频为什么从下架又变回已发布」这种问题就答不出来了 ——
 * 那需要中间那几行。</p>
 *
 * <h3>⚠️ 追加写，不提供 update / delete</h3>
 * <p>审计表一旦允许改写，它就不再是审计表。
 * {@code ContentReviewLogMapper} 里刻意只有 insert 和查询。</p>
 *
 * <h3>⚠️ 记 from 和 to 两个状态，缺一不可</h3>
 * <p>只记目标状态看不出「从哪来的」，而<b>非法流转恰恰是排查的重点</b>。
 * 出了事要能回答「谁在什么时候把什么从什么改成什么」，四个字段缺一不可：</p>
 * <ul>
 *   <li>{@code contentId} — 改的是哪条</li>
 *   <li>{@code fromStatus} / {@code toStatus} — 从什么改成什么</li>
 *   <li>{@code operatorId} — 谁改的（<b>不允许为 null</b>，见 Service 的取值校验）</li>
 *   <li>{@code reason} — 为什么（通过时可为空）</li>
 * </ul>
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
     * <p>用 Byte 而不是 int：状态在 {@code ContentStatusMachine} 里是 byte 常量，
     * 换成 int 会在每个调用点多一次手工窄化。</p>
     */
    @TableField("from_status")
    private Byte fromStatus;

    /** 变更<b>后</b>的状态（库里语义） */
    @TableField("to_status")
    private Byte toStatus;

    /**
     * 理由，长度按 trim 后 ≤255（对应 {@code notification.content} 的 varchar(255)）。
     *
     * <p>通过时可为 null；下架时<b>必填</b>（Service 校验）。</p>
     */
    @TableField("reason")
    private String reason;

    /**
     * 操作人（管理员）id。
     *
     * <p>⚠️ 逻辑上不允许为 null：{@code UserContextInterceptor} 拿不到可信头就抛 401，
     * 而 Controller 也拒绝传 null。
     * 「这次改动是谁做的」答不出来，审计就失去意义。</p>
     */
    @TableField("operator_id")
    private Long operatorId;

    @TableField(value = "created_at", fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
