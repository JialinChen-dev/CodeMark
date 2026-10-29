package com.codemark.interaction.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Day32 事件编解码契约（红测试）。
 *
 * <p>生产端与消费端必须共用同一份 JSON 规则，否则会出现「发得出去、收不回来」。
 * 用反射查找 {@code KafkaJsonCodec}，实现未落地时测试仍可编译，红灯原因明确。</p>
 *
 * <p>Oracle 来源：Day32 任务分解 §T2 与教学页块 B：
 * ① Long/long 序列化为字符串（19 位 id 不丢精度）；② 时间 ISO-8601；
 * ③ 未知字段不报错（未来加字段不炸老消息）；④ 秒为 0 时可能没有秒段，必须能解析。</p>
 */
class KafkaJsonCodecRedTest {

    private static final String CODEC = "com.codemark.interaction.messaging.KafkaJsonCodec";
    private static final long MSG_ID = 1234567890123456789L;

    @Test
    @DisplayName("C2-1：编码→解码字段全等，19 位 msgId 以字符串传输且精度不丢")
    void roundTripKeepsEveryField() {
        DanmakuEvent original = new DanmakuEvent(MSG_ID, 700L, 7L, "前方高能",
                new BigDecimal("12.35"), "#FFFFFF", (byte) 1,
                LocalDateTime.of(2026, 10, 24, 12, 34, 56), DanmakuEvent.CURRENT_VERSION);

        String encoded = encode(original);
        assertThat(encoded)
                .as("Long 必须写成字符串，否则消费端解析 19 位 id 会丢精度")
                .contains("\"msgId\":\"" + MSG_ID + "\"")
                .contains("\"version\":1");

        DanmakuEvent decoded = decode(encoded);

        assertThat(decoded.msgId()).isEqualTo(MSG_ID);
        assertThat(decoded.contentId()).isEqualTo(700L);
        assertThat(decoded.userId()).isEqualTo(7L);
        assertThat(decoded.text()).isEqualTo("前方高能");
        assertThat(decoded.playTime()).isEqualByComparingTo("12.35");
        assertThat(decoded.color()).isEqualTo("#FFFFFF");
        assertThat(decoded.mode()).isEqualTo((byte) 1);
        assertThat(decoded.sentAt()).isEqualTo(LocalDateTime.of(2026, 10, 24, 12, 34, 56));
        assertThat(decoded.version()).isEqualTo(DanmakuEvent.CURRENT_VERSION);
    }

    @Test
    @DisplayName("C2-2：多出的未知字段不报错（未来加字段不炸老消息）")
    void unknownFieldIsIgnored() {
        String encoded = encode(eventAt(LocalDateTime.of(2026, 10, 24, 12, 0, 0)));
        String withFutureField = encoded.substring(0, encoded.length() - 1) + ",\"futureField\":123}";

        DanmakuEvent decoded = decode(withFutureField);

        assertThat(decoded.msgId()).isEqualTo(MSG_ID);
        assertThat(decoded.text()).isEqualTo("前方高能");
    }

    @Test
    @DisplayName("C2-3：秒为 0 时 ISO 可能没有秒段，消费端仍必须解析成功")
    void wholeMinuteTimestampIsParseable() {
        String json = """
                {"msgId":"1234567890123456789","contentId":"700","userId":"7","text":"整分",
                 "playTime":12.35,"color":"#FFFFFF","mode":1,
                 "sentAt":"2026-10-24T12:00","version":1}""";

        DanmakuEvent decoded = decode(json);

        assertThat(decoded.sentAt()).isEqualTo(LocalDateTime.of(2026, 10, 24, 12, 0));
    }

    @Test
    @DisplayName("坏 JSON 抛出运行时异常，而不是解析出半条 null 事件")
    void malformedJsonThrows() {
        assertThatThrownBy(() -> decode("not-a-json"))
                .isInstanceOf(RuntimeException.class);
    }

    private static DanmakuEvent eventAt(LocalDateTime sentAt) {
        return new DanmakuEvent(MSG_ID, 700L, 7L, "前方高能", new BigDecimal("12.35"),
                "#FFFFFF", (byte) 1, sentAt, DanmakuEvent.CURRENT_VERSION);
    }

    private static String encode(Object payload) {
        Method method = codecMethod("encode", Object.class);
        try {
            return (String) method.invoke(null, payload);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        } catch (InvocationTargetException e) {
            throw asRuntime(e.getTargetException());
        }
    }

    private static DanmakuEvent decode(String json) {
        Method method = codecMethod("decode", String.class, Class.class);
        try {
            return (DanmakuEvent) method.invoke(null, json, DanmakuEvent.class);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        } catch (InvocationTargetException e) {
            throw asRuntime(e.getTargetException());
        }
    }

    private static Method codecMethod(String name, Class<?>... parameterTypes) {
        Class<?> type;
        try {
            type = Class.forName(CODEC);
        } catch (ClassNotFoundException e) {
            fail("尚未实现：" + CODEC);
            return null;
        }
        try {
            Method method = type.getMethod(name, parameterTypes);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            fail("KafkaJsonCodec 缺少 " + name + " 方法，签名与收发契约不一致");
            return null;
        }
    }

    private static RuntimeException asRuntime(Throwable target) {
        if (target instanceof RuntimeException runtime) {
            return runtime;
        }
        return new IllegalStateException(target);
    }
}
