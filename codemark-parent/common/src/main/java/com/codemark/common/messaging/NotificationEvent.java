package com.codemark.common.messaging;

/**
 * 通知事件（Day33 通道 B）。
 *
 * <p>⚠️ {@code content} 是<b>发布时定稿</b>的最终文案（含评论摘要），消费端不得再查
 * 评论表：评论被删/改后，已发出的通知不应改变内容，消费端也不该多一次 DB 读。</p>
 *
 * <p>判重<b>不用 eventId</b>：通知表的 5 列唯一索引
 * {@code (receiver_id, type, related_id, actor_id, biz_sub_id)} 才是幂等来源。
 * eventId 仅用于日志关联。</p>
 */
public record NotificationEvent(
        long eventId,
        long receiverId,    // 必填 > 0
        Long actorId,       // 可空；落库时 null -> 0 哨兵
        int type,           // NotificationType
        Long relatedId,     // 可空；落库时 null -> 0
        Long bizSubId,      // 可空；评论通知 = commentId，其余 0
        String content,     // 发布时定稿，<= 255
        long occurredAt,    // epoch millis
        int version
) {

    public static final int CURRENT_VERSION = 1;
}
