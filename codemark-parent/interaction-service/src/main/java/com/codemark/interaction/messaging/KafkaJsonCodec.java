package com.codemark.interaction.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * Day32 收发同源的 JSON 编解码。
 *
 * <p>为什么必须「同源」：发送侧与消费侧各配一份 mapper，任何一条规则不同都会变成
 * 「发得出去、收不回来」—— 而这类故障在发送侧的测试里完全看不见。</p>
 *
 * <p>四条规则，缺一条就有一类消息会静默丢：</p>
 * <ol>
 *   <li><b>Long/long 转字符串</b>：19 位雪花 id 走 JSON number 到消费端会丢精度
 *       （前端是同一原因，见 Day31 生产者测试）。</li>
 *   <li><b>时间写 ISO-8601</b>：{@code WRITE_DATES_AS_TIMESTAMPS} 打开会写成 epoch 秒，
 *       人不可读、也不好排查。</li>
 *   <li><b>未知字段不报错</b>：未来给事件加字段时，老代码读到新消息不能直接炸。
 *       ⚠️ Jackson 原生 {@code JsonMapper} 默认是<b>报错</b>（{@code FAIL_ON_UNKNOWN_PROPERTIES=true}），
 *       这条必须显式关掉。</li>
 *   <li><b>时间格式不写死</b>：production 端 ISO 输出在秒为 0 时可能只有 {@code 2026-10-24T12:00}
 *       （无秒段）。因此自定义 {@code yyyy-MM-dd'T'HH:mm:ss} 反序列化器会让整分消息必失败，
 *       只能交给 JavaTimeModule 的 ISO 解析。</li>
 * </ol>
 *
 * <p>工具类，无状态、不注册为 bean：{@code KafkaEventPublisher} 与消费者在同一个包内直接调用，
 * 避免经过 Spring 注入后再有人给它配第二份 mapper。</p>
 */
public final class KafkaJsonCodec {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .addModule(longAsString())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private KafkaJsonCodec() {
    }

    /**
     * 序列化。失败必须抛出去：吞掉等于静默丢消息。
     *
     * @throws IllegalStateException 本地序列化失败（调用方据此回退或让请求失败）
     */
    public static String encode(Object payload) {
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Kafka 事件序列化失败", e);
        }
    }

    /**
     * 反序列化。
     *
     * @throws IllegalArgumentException 消息不是合法 JSON 或与目标类型不匹配（坏消息，不可重试）
     */
    public static <T> T decode(String json, Class<T> type) {
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Kafka 事件反序列化失败：" + type.getSimpleName(), e);
        }
    }

    private static SimpleModule longAsString() {
        SimpleModule module = new SimpleModule();
        module.addSerializer(Long.class, ToStringSerializer.instance);
        module.addSerializer(Long.TYPE, ToStringSerializer.instance);
        return module;
    }
}
