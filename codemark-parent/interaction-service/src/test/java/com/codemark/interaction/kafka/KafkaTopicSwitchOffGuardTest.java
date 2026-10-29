package com.codemark.interaction.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T3 回归：开关关闭时不声明 topic、不接触 Kafka。
 * 依赖未引入时本就不可能存在 NewTopic bean；实现落地后这条会真正执行。
 */
@SpringBootTest
class KafkaTopicSwitchOffGuardTest {

    private static final String NEW_TOPIC = "org.apache.kafka.clients.admin.NewTopic";

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("T3：codemark.kafka.enabled 默认关闭 → 没有任何 NewTopic")
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void switchOffDeclaresNoTopics() throws Exception {
        // 依赖必须在类路径上：缺 Kafka 时静默 return 会让这条永远「绿」，等于没有守护
        Class<?> newTopicType = Class.forName(NEW_TOPIC);
        Map<String, Object> topics = (Map<String, Object>) context.getBeansOfType((Class) newTopicType);
        assertThat(topics).as("开关关闭时不得声明 topic").isEmpty();
    }
}
