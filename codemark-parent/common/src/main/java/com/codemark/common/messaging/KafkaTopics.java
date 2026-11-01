package com.codemark.common.messaging;

/**
 * Kafka topic 名的唯一来源（Day33 收口）。
 *
 * <p>此前常量只在 {@code interaction-service} 的 {@code KafkaTopicConfig} 里，
 * content-service 要用就得写字面量 —— 两边一旦漂移，症状是「发得出去、没人消费」，
 * 而且不会有任何报错。放到 common 后，生产者和消费者引用同一个常量。</p>
 */
public final class KafkaTopics {

    /** 弹幕事件（Day31/32） */
    public static final String TOPIC_DANMAKU = "codemark.danmaku";

    /** 点赞计数事件（Day33 通道 A） */
    public static final String TOPIC_LIKE = "codemark.like";

    /** 通知事件（Day33 通道 B） */
    public static final String TOPIC_NOTIFICATION = "codemark.notification";

    private KafkaTopics() {
    }
}
