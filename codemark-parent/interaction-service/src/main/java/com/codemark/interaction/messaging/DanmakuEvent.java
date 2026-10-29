package com.codemark.interaction.messaging;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 弹幕异步事件（Day31 生产 / Day32 消费的跨天契约）。
 * {@code msgId} 就是最终落库主键，消费端必须带着它插入，不能用库自增。
 */
public record DanmakuEvent(
        Long msgId,
        Long contentId,
        Long userId,
        String text,
        BigDecimal playTime,
        String color,
        Byte mode,
        LocalDateTime sentAt,
        int version) {

    /** 首版；加字段必须升版本，消费端按它选择兼容分支 */
    public static final int CURRENT_VERSION = 1;
}
