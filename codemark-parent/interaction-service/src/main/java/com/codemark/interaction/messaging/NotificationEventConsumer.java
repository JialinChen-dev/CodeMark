package com.codemark.interaction.messaging;

import com.codemark.common.messaging.KafkaJsonCodec;
import com.codemark.common.messaging.KafkaTopics;
import com.codemark.common.messaging.NotificationEvent;
import com.codemark.common.notify.NotificationType;
import com.codemark.interaction.service.NotificationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 通知消费者（Day33 通道 B）。
 *
 * <p>与生产者同服务：自产自消。这不改变「通知表是唯一真相」——
 * 拉接口读的仍是同一张表。</p>
 *
 * <p>三条校验必须在落库前：版本、receiverId、type、content 长度。
 * 坏消息抛异常不 ack（宁可卡分区，也不把非法值写进库）；
 * 重复消息交给 5 列唯一索引吸收，消费者不做应用层判重。</p>
 *
 * <p><b>不注入</b> ContentFeignClient / ContentCommentMapper / NotificationAssembler：
 * 文案与接收人都在发布时定稿，消费端不该再有跨服务调用或评论表读取。</p>
 */
@Component
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class NotificationEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationEventConsumer.class);

    /** notification.content 是 varchar(255) */
    private static final int CONTENT_MAX = 255;

    private final NotificationService notificationService;

    public NotificationEventConsumer(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = KafkaTopics.TOPIC_NOTIFICATION,
            groupId = "${codemark.kafka.groups.notification:codemark-notification-consumer}")
    public void onNotificationBatch(List<ConsumerRecord<String, String>> records,
                                    Acknowledgment ack) {
        if (records.isEmpty()) {
            return;
        }
        for (ConsumerRecord<String, String> record : records) {
            NotificationEvent event = KafkaJsonCodec.decode(record.value(), NotificationEvent.class);
            validate(event);
            Long written = notificationService.writeNotification(event.receiverId(),
                    event.actorId(), event.type(), event.relatedId(),
                    event.bizSubId(), event.content());
            if (written == null || written == 0L) {
                log.debug("[notification] 已过滤或已存在 receiver={} type={}",
                        event.receiverId(), event.type());
            }
        }
        ack.acknowledge();
    }

    private void validate(NotificationEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("通知事件为空");
        }
        if (event.version() != NotificationEvent.CURRENT_VERSION) {
            throw new IllegalArgumentException("不认识的通知事件版本：" + event.version());
        }
        if (event.receiverId() <= 0) {
            throw new IllegalArgumentException("receiverId 非法：" + event.receiverId());
        }
        if (!NotificationType.isKnown(event.type())) {
            throw new IllegalArgumentException("通知类型非法：" + event.type());
        }
        if (event.content() == null || event.content().isBlank()) {
            throw new IllegalArgumentException("通知文案为空");
        }
        if (event.content().length() > CONTENT_MAX) {
            throw new IllegalArgumentException("通知文案超长：" + event.content().length());
        }
        if (event.occurredAt() <= 0) {
            throw new IllegalArgumentException("occurredAt 非法：" + event.occurredAt());
        }
    }
}
