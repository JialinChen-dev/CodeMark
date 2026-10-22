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

    @Schema(description = "关联业务ID（内容ID/评论ID），0=无关联")    @TableField("related_id")
    private Long relatedId;

    /**
     * 同一关联对象下的<b>具体业务记录</b>：评论通知填 commentId，其余类型恒 0。
     *
     * <p>为什么需要这一列：{@code related_id} 对评论通知必须填 contentId（前端拿它跳转），
     * 于是唯一索引会把「同一个人对同一条内容的多条评论」压成一条 —— 话不一样，被回复者却收不到。
     * 拆出这一列后，{@code related_id} 只管跳转，去重粒度由它负责。</p>
     *
     * <p>NOT NULL DEFAULT 0，理由同 {@link #actorId}：MySQL 唯一索引不认为两个 NULL 互为重复。</p>
     */
    @Schema(description = "同一关联下的具体业务记录ID（评论通知=评论ID，其余=0）")
    @TableField("biz_sub_id")
    private Long bizSubId;

    /**
     * 触发者用户ID，<b>0 = 系统通知（无触发者）</b>。
     *
     * <p>⚠️ 必须 NOT NULL，且 0 是哨兵值 —— 这是 Day23 的地基：</p>
     * <ul>
     *   <li><b>为什么需要这一列</b>：去重键是
     *       {@code (receiver_id, type, related_id, actor_id)}。少了 actor_id，
     *       症状是「我先点赞占位 → 别人点赞我收不到」，
     *       而<b>单测抓不到</b>（必须两个人互动才暴露）。</li>
     *   <li><b>为什么不能可空</b>：MySQL 唯一索引<b>不认为两个 NULL 互为重复</b>
     *       （{@code NULL != NULL} 恒成立）。系统通知 actor_id 为 NULL 时，
     *       同一个人收两次系统通知会插进两行，去重形同虚设。
     *       这个坑在 {@code tag.deleted_at}（Day11）已踩过一次。</li>
     * </ul>
     * <p>业务规定"自己操作自己不产生通知"，所以 0 永远不会真的入库。</p>
     */
    @Schema(description = "触发者用户ID，0=系统通知（无触发者）")
    @TableField("actor_id")
    private Long actorId;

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
