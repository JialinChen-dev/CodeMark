package com.codemark.interaction.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/**
 * Day31 Kafka 发送侧配置（前缀 {@code codemark.kafka}）。
 * 开关与 topic 形状只从这里读，业务代码不出现字面量。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "codemark.kafka")
public class KafkaPublishProperties {

    /**
     * 唯一开关，默认关闭：关闭时发弹幕仍同步落库。
     * 生产者内部不再判断它 —— 两处各判一次必然出现「以为发了其实没发」的静默丢失。
     */
    private boolean enabled = false;

    private Topic topic = new Topic();

    /**
     * topic 形状缺配置即启动失败（漂移点 P9）。
     *
     * <p>此前 {@link Topic} 自带 {@code partitions=3 / replicas=1} 的 Java 默认值，
     * 与 yml 里同一组数字重复 —— 删掉 yml 键不会报错，只是静默回落默认值，
     * 看起来「什么都没变」，于是改分区的意图悄悄失效。</p>
     *
     * <p>现在改成「配置唯一来源」：yml / .env 没给就起不来。
     * 分区数是有后果的值（{@code 3} 是 MVP 冻结值，改成别的会让同 contentId 迁分区、保序失效），
     * 这种值不该由代码替人猜。</p>
     */
    @PostConstruct
    void requireTopicShape() {
        if (topic.getPartitions() <= 0 || topic.getReplicas() <= 0) {
            throw new IllegalStateException(
                    "codemark.kafka.topic 配置缺失或非法（partitions=" + topic.getPartitions()
                            + ", replicas=" + topic.getReplicas() + "）—— 检查 application.yml");
        }
    }

    @Getter
    @Setter
    public static class Topic {

        /** 3 是 MVP 冻结值：消费者上线后加分区会让同 contentId 迁走，保序永久失效 */
        private int partitions;

        /** 本地是 1；生产必须随 broker 数改，不得被代码写死 */
        private int replicas;
    }
}
