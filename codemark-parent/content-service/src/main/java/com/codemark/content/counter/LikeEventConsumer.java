package com.codemark.content.counter;

import com.codemark.common.messaging.KafkaJsonCodec;
import com.codemark.common.messaging.KafkaTopics;
import com.codemark.common.messaging.LikeEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 点赞计数消费者（Day33 通道 A）。
 *
 * <p>消费模型与 Day32 弹幕完全一致：batch + manual，先计数后 ack，异常不吞也不 ack
 * （消息留在 broker 重投，靠 Lua 里的 ZSet 判重吸收重复）。</p>
 *
 * <p><b>不注入</b> NotificationService / ContentFeignClient：消费热路径不许跨服务调用，
 * 也不该在这里反查内容状态（点赞是历史事实）。</p>
 */
@Component
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class LikeEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(LikeEventConsumer.class);

    private final ContentCounterService counterService;

    public LikeEventConsumer(ContentCounterService counterService) {
        this.counterService = counterService;
    }

    @KafkaListener(topics = KafkaTopics.TOPIC_LIKE,
            groupId = "${codemark.kafka.groups.like-count:codemark-content-like-count}")
    public void onLikeBatch(List<ConsumerRecord<String, String>> records, Acknowledgment ack) {
        if (records.isEmpty()) {
            // 空批没有 offset 可确认
            return;
        }
        for (ConsumerRecord<String, String> record : records) {
            LikeEvent event = KafkaJsonCodec.decode(record.value(), LikeEvent.class);
            Long applied = counterService.apply(event);
            if (applied != null && applied < 0) {
                log.debug("[like-counter] 重复事件已跳过 eventId={}", event.eventId());
            }
        }
        ack.acknowledge();
    }
}
