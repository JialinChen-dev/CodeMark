package com.codemark.interaction.config;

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

    /** topic 名的唯一来源：Day33 的点赞/通知生产者直接复用，禁止再写字面量 */
    public static final String TOPIC_DANMAKU = "codemark.danmaku";
    public static final String TOPIC_LIKE = "codemark.like";
    public static final String TOPIC_NOTIFICATION = "codemark.notification";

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
