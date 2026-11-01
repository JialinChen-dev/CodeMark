package com.codemark.interaction.kafka;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day31 红灯：配置契约（不依赖 Kafka 客户端）。
 * 直接读主 application.yml —— 测试用 application.yml 会遮蔽它，不能走 Environment。
 */
class KafkaConfigRedTest {

    private static Map<String, Object> root;

    @BeforeAll
    static void loadMainYaml() throws Exception {
        Path path = Path.of("src/main/resources/application.yml");
        try (InputStream in = Files.newInputStream(path)) {
            root = new Yaml().load(in);
        }
    }

    @Test
    @DisplayName("B1：Kafka 开关默认关闭，弹幕仍走同步落库")
    void switchDefaultsOff() {
        // Day33：开关改为环境变量占位符，默认值仍是 false；只读 YAML 不会解析占位符，
        // 所以这里断言「默认值」而不是解析后的布尔值
        assertThat(value("codemark.kafka.enabled")).asString()
                .isEqualTo("${CODEMARK_KAFKA_ENABLED:false}");
    }

    @Test
    @DisplayName("B6：bootstrap 地址可被 KAFKA_ADDR 覆盖")
    void bootstrapConfigured() {
        assertThat(value("spring.kafka.bootstrap-servers")).asString().contains("KAFKA_ADDR");
    }

    @Test
    @DisplayName("B2/B4：value 用 String、acks=all、max.block.ms 有上限")
    void producerConfigured() {
        assertThat(value("spring.kafka.producer.key-serializer"))
                .isEqualTo("org.apache.kafka.common.serialization.StringSerializer");
        assertThat(value("spring.kafka.producer.value-serializer"))
                .isEqualTo("org.apache.kafka.common.serialization.StringSerializer");
        assertThat(value("spring.kafka.producer.acks")).isEqualTo("all");
        assertThat(value("spring.kafka.producer.properties.max.block.ms")).isEqualTo(5000);
    }

    @Test
    @DisplayName("T4：生产端调优参数有明确取值（攒批 / 压缩 / 投递上限）")
    void producerTuningConfigured() {
        assertThat(value("spring.kafka.producer.compression-type")).isEqualTo("lz4");
        assertThat(value("spring.kafka.producer.properties.linger.ms")).isEqualTo(5);
        assertThat(value("spring.kafka.producer.properties.batch.size")).isEqualTo(32768);
        assertThat(value("spring.kafka.producer.properties.delivery.timeout.ms")).isEqualTo(30000);
        assertThat(value("spring.kafka.admin.fail-fast")).isEqualTo(false);
    }

    @Test
    @DisplayName("T4：delivery ≥ linger + request.timeout（否则首次发送就 ConfigException）")
    void deliveryTimeoutHonoursKafkaRule() {
        int linger = (Integer) value("spring.kafka.producer.properties.linger.ms");
        int request = (Integer) value("spring.kafka.producer.properties.request.timeout.ms");
        int delivery = (Integer) value("spring.kafka.producer.properties.delivery.timeout.ms");

        assertThat(delivery).as("Kafka ProducerConfig 的硬校验，不满足时 Kafka 通道等于永久失效")
                .isGreaterThanOrEqualTo(linger + request);
    }

    @Test
    @DisplayName("B7：topic 分区与副本来自配置")
    void topicShapeConfigured() {
        assertThat(value("codemark.kafka.topic.partitions")).isEqualTo(3);
        assertThat(value("codemark.kafka.topic.replicas")).isEqualTo(1);
    }

    /**
     * 按点分路径取值；缺失返回 null（断言失败时能直接看出缺哪个键）。
     * 逐级下探，遇到 {@code properties} 这类以字面量点分键为子项的 map 时，
     * 把剩余路径整体当成一个键 —— {@code max.block.ms} 在 YAML 里是单键，不是三层嵌套。
     */
    private Object value(String dotted) {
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
