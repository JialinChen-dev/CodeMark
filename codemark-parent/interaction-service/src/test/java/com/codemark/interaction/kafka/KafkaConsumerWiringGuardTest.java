package com.codemark.interaction.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day32 默认关闭的守护（当前应保持绿）。
 *
 * <p>消费者与 topic 声明都挂在 {@code codemark.kafka.enabled} 上：关闭时既不装配消费者，
 * 也不会在启动期连 broker。这条测试防止实现阶段把条件装配漏掉。</p>
 */
@SpringBootTest
class KafkaConsumerWiringGuardTest {

    private static final String CONSUMER_CLASS = "com.codemark.interaction.messaging.DanmakuEventConsumer";

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("C10-1：开关关闭时不装配消费者（默认路径零变化）")
    void switchOffDoesNotWireConsumer() {
        boolean wired = false;
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type;
            try {
                type = context.getType(name);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (type != null && CONSUMER_CLASS.equals(type.getName())) {
                wired = true;
                break;
            }
        }

        assertThat(wired)
                .as("codemark.kafka.enabled=false 时必须零 Kafka 消费端装配")
                .isFalse();
    }
}
