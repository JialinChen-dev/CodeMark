package com.codemark.interaction.kafka;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day32 消费端配置契约（红测试）。
 *
 * <p>只读 yml 与 .env.example，不依赖任何消费端实现类 —— 实现未落地时也能编译并跑出红灯。</p>
 *
 * <p>Oracle 来源：Day32 任务分解 §3 / §10（Q1 不做 DLT、Q2 消费组单源、Q3 Boot 全局 listener
 * 配置）、Day31 的 KafkaConfigRedTest 口径。测试 yml 会遮蔽主 yml，因此两份都要读。</p>
 */
class KafkaConsumerConfigRedTest {

    private static Map<String, Object> main;
    private static Map<String, Object> test;

    @BeforeAll
    static void loadYaml() throws Exception {
        main = load(Path.of("src/main/resources/application.yml"));
        test = load(Path.of("src/test/resources/application.yml"));
    }

    @Test
    @DisplayName("消费组单源：group-id 走 KAFKA_GROUP，默认 codemark-danmaku-consumer")
    void consumerGroupIsSingleSourced() {
        assertThat(value(main, "spring.kafka.consumer.group-id"))
                .isEqualTo("${KAFKA_GROUP:codemark-danmaku-consumer}");
    }

    @Test
    @DisplayName("反序列化用 String、关自动提交、无位点时从头读、单批 500")
    void consumerReadsStringAndControlsOffset() {
        assertThat(value(main, "spring.kafka.consumer.key-deserializer"))
                .isEqualTo("org.apache.kafka.common.serialization.StringDeserializer");
        assertThat(value(main, "spring.kafka.consumer.value-deserializer"))
                .isEqualTo("org.apache.kafka.common.serialization.StringDeserializer");
        assertThat(value(main, "spring.kafka.consumer.enable-auto-commit")).isEqualTo(false);
        assertThat(value(main, "spring.kafka.consumer.auto-offset-reset")).isEqualTo("earliest");
        assertThat(value(main, "spring.kafka.consumer.max-poll-records")).isEqualTo(500);
    }

    @Test
    @DisplayName("Boot 全局 listener：batch + manual + 3 并发 + 缺 topic 不拖垮启动")
    void listenerUsesBatchManualGlobally() {
        assertThat(value(main, "spring.kafka.listener.type")).isEqualTo("batch");
        assertThat(value(main, "spring.kafka.listener.ack-mode")).isEqualTo("manual");
        assertThat(value(main, "spring.kafka.listener.concurrency")).isEqualTo(3);
        assertThat(value(main, "spring.kafka.listener.missing-topics-fatal")).isEqualTo(false);
    }

    @Test
    @DisplayName("测试 yml 必须有一份最小同构消费端配置，且不自动启动消费线程")
    void testYamlMirrorsConsumerAndKeepsListenerOff() {
        assertThat(value(test, "spring.kafka.consumer.group-id"))
                .as("测试 yml 遮蔽主 yml，缺它会让 enabled=true 的上下文测试在占位符解析时启动失败")
                .isEqualTo("codemark-danmaku-consumer");
        assertThat(value(test, "spring.kafka.consumer.key-deserializer"))
                .as("缺反序列化器不会报错，只会静默用 Boot 默认的 StringDeserializer —— 但显式同构才算「镜像」")
                .isEqualTo("org.apache.kafka.common.serialization.StringDeserializer");
        assertThat(value(test, "spring.kafka.consumer.value-deserializer"))
                .isEqualTo("org.apache.kafka.common.serialization.StringDeserializer");
        assertThat(value(test, "spring.kafka.consumer.enable-auto-commit")).isEqualTo(false);
        assertThat(value(test, "spring.kafka.consumer.auto-offset-reset")).isEqualTo("earliest");
        assertThat(value(test, "spring.kafka.consumer.max-poll-records"))
                .as("批大小漂移会让「测试里绿的批」与「生产里的批」不是同一件事")
                .isEqualTo(500);
        assertThat(value(test, "spring.kafka.listener.auto-startup")).isEqualTo(false);
        assertThat(value(test, "spring.kafka.listener.type")).isEqualTo("batch");
        assertThat(value(test, "spring.kafka.listener.ack-mode")).isEqualTo("manual");
    }

    @Test
    @DisplayName("P13：测试 yml 遮蔽主 yml —— 主 yml 里「测试也必须有一份」的键不能漏")
    void testYamlCoversKeysMainYamlWouldOtherwiseSupply() {
        // 测试 yml 不是「在主 yml 基础上补齐」，而是整体遮蔽。主 yml 里这些键一旦
        // 只存在于主 yml，测试环境就会静默用「框架默认值」，于是测试绿、生产红。
        // 这里逐个钉住，新增此类键时记得同步（这是 P13 收敛后仍需人工保持的部分）。
        for (String key : List.of(
                "jwt.secret",
                "jwt.expire",
                "codemark.kafka.topic.partitions",
                "codemark.kafka.topic.replicas",
                "codemark.danmaku.heartbeat.send-interval-ms",
                "codemark.danmaku.heartbeat.receive-timeout-ms")) {
            assertThat(value(test, key))
                    .as("测试 yml 缺 " + key + "：测试会静默改用框架默认值，与生产行为不同")
                    .isNotNull();
        }
    }

    @Test
    @DisplayName(".env.example 暴露 KAFKA_GROUP，避免组名只活在 yml 里")
    void envTemplateDeclaresKafkaGroup() throws Exception {
        String env = Files.readString(Path.of("../../.env.example"));
        assertThat(env).contains("KAFKA_GROUP=codemark-danmaku-consumer");
    }

    private static Map<String, Object> load(Path path) throws Exception {
        try (InputStream in = Files.newInputStream(path)) {
            return new Yaml().load(in);
        }
    }

    /**
     * 按点分路径取值；缺失返回 null（断言失败时能直接看出缺哪个键）。
     * {@code properties} 这类以字面量点分键为子项的 map，把剩余路径整体当成一个键。
     */
    private static Object value(Map<String, Object> root, String dotted) {
        Object current = root;
        String[] parts = dotted.split("\\.");
        for (int i = 0; i < parts.length; i++) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            if (map.containsKey(parts[i])) {
                current = map.get(parts[i]);
                continue;
            }
            return map.get(String.join(".", java.util.Arrays.copyOfRange(parts, i, parts.length)));
        }
        return current;
    }
}
