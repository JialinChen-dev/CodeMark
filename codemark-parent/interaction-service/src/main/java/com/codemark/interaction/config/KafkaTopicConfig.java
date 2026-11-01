package com.codemark.interaction.config;

import com.codemark.common.messaging.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Day31 三个 topic 的声明。开关关闭时不创建任何 topic，也不接触 broker。
 */
@Configuration
@ConditionalOnProperty(name = "codemark.kafka.enabled", havingValue = "true")
public class KafkaTopicConfig {

    /** topic 名的唯一来源已迁到 common；这里保留同名别名，避免 Day31/32 的引用大面积改动 */
    public static final String TOPIC_DANMAKU = KafkaTopics.TOPIC_DANMAKU;
    public static final String TOPIC_LIKE = KafkaTopics.TOPIC_LIKE;
    public static final String TOPIC_NOTIFICATION = KafkaTopics.TOPIC_NOTIFICATION;

    private final KafkaPublishProperties properties;

    public KafkaTopicConfig(KafkaPublishProperties properties) {
        this.properties = properties;
    }

    @Bean
    public NewTopic danmakuTopic() {
        return newTopic(TOPIC_DANMAKU);
    }

    @Bean
    public NewTopic likeTopic() {
        return newTopic(TOPIC_LIKE);
    }

    @Bean
    public NewTopic notificationTopic() {
        return newTopic(TOPIC_NOTIFICATION);
    }

    /** 分区/副本从配置取：写死 replicas(1) 会让生产环境的 topic 只有一份副本 */
    private NewTopic newTopic(String name) {
        KafkaPublishProperties.Topic shape = properties.getTopic();
        return new NewTopic(name, shape.getPartitions(), (short) shape.getReplicas());
    }
}
