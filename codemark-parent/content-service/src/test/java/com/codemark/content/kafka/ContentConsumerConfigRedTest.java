package com.codemark.content.kafka;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day33 通道 A：content-service 消费端配置（红测试）。
 *
 * <p>Seam：<b>配置文件本身</b>。这类错误的共同点是「不报错，只是静默用默认值」：
 * 写成 {@code spring.redis.*} 回落 localhost、漏写 {@code type: batch} 让
 * {@code List<ConsumerRecord>} 签名不成立、把 {@code auto-startup} 留在 true
 * 让每个 {@code @SpringBootTest} 去连 127.0.0.1:1。所以只能逐条断言文本，
 * 不能靠「启动成功」来证明配置对。</p>
 *
 * <p>Oracle 来源：Day33 计划 §3.3 S1–S13 与教学页 §3.2，不是实现。</p>
 */
class ContentConsumerConfigRedTest {

    private static final Path CONTENT_MAIN = Path.of("src/main/resources/application.yml");
    private static final Path CONTENT_TEST = Path.of("src/test/resources/application.yml");
    private static final Path INTERACTION_MAIN = Path.of("../interaction-service/src/main/resources/application.yml");
    private static final Path ENV_EXAMPLE = Path.of("../../.env.example");

    @Test
    @DisplayName("C1-1：consumer 五项齐备（反序列化器 / 关闭自动提交 / earliest / 批大小）")
    void consumerCoreSettingsPresent() throws IOException {
        String yml = read(CONTENT_MAIN);

        assertThat(yml)
                .as("content-service 目前完全没有 spring.kafka.consumer 配置，消费者无从谈起")
                .contains("spring:")
                .contains("kafka:")
                .contains("bootstrap-servers:")
                .contains("org.apache.kafka.common.serialization.StringDeserializer")
                .contains("enable-auto-commit: false")
                .contains("auto-offset-reset: earliest")
                .contains("max-poll-records: 500");
    }

    @Test
    @DisplayName("C1-2：容器必须是 batch + manual（漏写 type 会让 List 签名不成立）")
    void listenerMustBeBatchAndManual() throws IOException {
        String yml = read(CONTENT_MAIN);

        assertThat(yml)
                .as("默认是 single + record ack：签名对不上时启动期才报，或根本不报")
                .contains("listener:")
                .contains("type: batch")
                .contains("ack-mode: manual")
                .contains("missing-topics-fatal: false")
                .contains("fail-fast: false");
    }

    @Test
    @DisplayName("C1-3：测试 yml 不自动启动消费者，也不连真 broker")
    void testProfileDoesNotTouchBroker() throws IOException {
        String yml = read(CONTENT_TEST);

        assertThat(yml)
                .as("不隔离的话，每一个 @SpringBootTest 都会尝试连接 127.0.0.1:1 并刷重连日志")
                .contains("bootstrap-servers: 127.0.0.1:1")
                .contains("auto-startup: false")
                .contains("auto-create: false");
    }

    @Test
    @DisplayName("C1-4：两个服务共用一个开关；两个消费组名各自可配")
    void singleSwitchAcrossServices() throws IOException {
        String content = read(CONTENT_MAIN);
        String interaction = read(INTERACTION_MAIN);
        String env = read(ENV_EXAMPLE);

        assertThat(content)
                .as("content-service 的开关必须引用同一环境变量")
                .contains("${CODEMARK_KAFKA_ENABLED:false}");
        assertThat(interaction)
                .as("interaction-service 的开关目前写死 false，异步永远打不开")
                .contains("${CODEMARK_KAFKA_ENABLED:false}")
                .doesNotContain("enabled: false");

        assertThat(content)
                .as("点赞计数消费组必须显式写自己的名字，不能复用弹幕组")
                .contains("like-count");
        assertThat(interaction)
                .contains("groups:")
                .contains("notification");

        assertThat(env)
                .as("环境变量清单必须与代码同源，否则部署时没人知道要开哪个键")
                .contains("CODEMARK_KAFKA_ENABLED")
                .contains("LIKE_COUNT_GROUP")
                .contains("NOTIFICATION_GROUP");
    }

    private static String read(Path path) throws IOException {
        assertThat(Files.exists(path))
                .as("缺少配置文件：%s（测试 cwd 应为模块目录）", path.toAbsolutePath())
                .isTrue();
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}
