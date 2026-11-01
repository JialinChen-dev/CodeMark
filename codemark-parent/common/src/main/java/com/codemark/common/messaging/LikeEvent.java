package com.codemark.common.messaging;

/**
 * 点赞计数事件（Day33 通道 A）。
 *
 * <p>⚠️ 不带 {@code authorId}：通知已改为独立的 {@link NotificationEvent}，
 * 计数通道不需要作者。可空字段是坏消息来源，能删就删。</p>
 *
 * <p>幂等键是 {@code eventId}（消费端 ZSet 判重），必须由生产端生成，
 * 消费端不得重新生成。</p>
 */
public record LikeEvent(
        long eventId,
        long contentId,
        long userId,
        int delta,          // +1 / -1
        long occurredAt,    // epoch millis；判重 ZSet 的 score，必须 > 0
        int version
) {

    public static final int CURRENT_VERSION = 1;
}
