package com.codemark.interaction.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Day31 红灯：开关打开时声明三个 topic。
 * 不引入 Kafka 依赖，用 Class.forName + 反射读取 NewTopic，避免测试与实现代码互相绑死。
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
class KafkaTopicDeclarationRedTest {

    private static final String NEW_TOPIC = "org.apache.kafka.clients.admin.NewTopic";

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("B7：三个 topic 由应用声明，分区 3 / 副本 1")
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void declaresThreeTopics() throws Exception {
        assertThatCode(() -> Class.forName(NEW_TOPIC))
                .as("Kafka 依赖尚未引入：缺少 spring-kafka，无法声明 NewTopic")
                .doesNotThrowAnyException();

        Class<?> newTopicType = Class.forName(NEW_TOPIC);
        Map<String, Object> topics = (Map<String, Object>) context.getBeansOfType((Class) newTopicType);
        assertThat(topics).as("三个 topic 必须各声明一个 NewTopic bean").hasSize(3);

        Set<String> names = topics.values().stream()
                .map(topic -> invoke(topic, "name"))
                .map(String::valueOf)
                .collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder(
                "codemark.danmaku", "codemark.like", "codemark.notification");

        Object danmaku = topics.values().stream()
                .filter(topic -> "codemark.danmaku".equals(invoke(topic, "name")))
                .findFirst()
                .orElseThrow();
        assertThat(invoke(danmaku, "numPartitions")).isEqualTo(3);
        assertThat(invoke(danmaku, "replicationFactor")).isEqualTo((short) 1);
    }

    private Object invoke(Object target, String method) {
        try {
            Method declared = target.getClass().getMethod(method);
            return declared.invoke(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("NewTopic 缺少方法 " + method, e);
        }
    }
}
