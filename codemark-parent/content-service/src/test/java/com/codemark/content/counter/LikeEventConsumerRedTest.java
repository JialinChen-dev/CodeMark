package com.codemark.content.counter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mockingDetails;

/**
 * Day33 通道 A：点赞计数消费者（红测试）。
 *
 * <p>Seam：容器里的 {@code LikeEventConsumer} 上带 {@code @KafkaListener} 的批量方法。
 * 用反射定位，实现未落地时测试仍可编译、红灯原因明确（与 Day32 的
 * {@code DanmakuEventConsumerRedTest} 同一套做法）。</p>
 *
 * <p>⚠️ content-service 目前<b>没有 spring-kafka 依赖</b>（那是 T1 的事），
 * 所以这里连 {@code ConsumerRecord} / {@code Acknowledgment} 都不能直接 import；
 * 全部按类名反射构造/代理。这不是为了绕开编译，而是让「依赖缺失」本身继续是一个红灯，
 * 而不是用测试把依赖偷偷补上。</p>
 *
 * <p>Oracle：先消费、后提交；异常不吞也不 ack；空批不 ack；组名独立；
 * 消费端不持有 Feign / 通知依赖。事件用<b>手写 JSON</b>而不是 Codec 生成 ——
 * 坏消息不能依赖编码器造出来。</p>
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
class LikeEventConsumerRedTest {

    private static final String CONSUMER_CLASS = "com.codemark.content.counter.LikeEventConsumer";
    private static final String COUNTER_CLASS = "com.codemark.content.counter.ContentCounterService";
    private static final String LISTENER_ANNOTATION = "org.springframework.kafka.annotation.KafkaListener";
    private static final String ACK_CLASS = "org.springframework.kafka.support.Acknowledgment";
    private static final String RECORD_CLASS =
            "org.apache.kafka.clients.consumer.ConsumerRecord";
    private static final String TOPIC = "codemark.like";
    private static final long CONTENT_ID = 700L;

    @Autowired
    private org.springframework.context.ApplicationContext context;

    private Object consumer;
    private Method listener;
    private Object counterMock;
    private AtomicReference<RuntimeException> counterFailure;
    private AtomicInteger ackCount;

    @BeforeEach
    void setUp() throws Exception {
        consumer = findConsumer();
        listener = findBatchListener(consumer.getClass());
        counterFailure = new AtomicReference<>();
        counterMock = Mockito.mock(Class.forName(COUNTER_CLASS), invocation -> {
            if (counterFailure.get() != null) {
                throw counterFailure.get();
            }
            return -1L;
        });
        replaceCounterField(consumer, counterMock);
        ackCount = new AtomicInteger();
    }

    @Test
    @DisplayName("C7-1：一批两条 → apply 两次、ack 一次")
    void successPathAppliesThenAcks() throws Exception {
        invoke(records(raw(11L, 1, 1), raw(12L, 1, 1)));

        assertThat(invocations()).hasSize(2);
        assertThat(ackCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("C7-2：批内重复事件仍逐条交给计数底座（去重由 Lua 的 ZADD NX 负责）")
    void duplicatesArePassedToCounter() throws Exception {
        invoke(records(raw(11L, 1, 1), raw(11L, 1, 1)));

        assertThat(invocations())
                .as("消费者不做应用层判重；判重必须留在 Lua 里，否则并发下会漏")
                .hasSize(2);
        assertThat(ackCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("C7-3：坏 JSON 抛异常，不吞、不计数、不提交")
    void malformedJsonThrows() throws Exception {
        assertThatThrownBy(() -> invoke(records("not-a-json")))
                .isInstanceOf(RuntimeException.class);

        assertThat(invocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C7-4：计数抛异常时不提交 offset（消息留在 broker 重投）")
    void counterFailureDoesNotAck() throws Exception {
        counterFailure.set(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> invoke(records(raw(11L, 1, 1))))
                .isInstanceOf(IllegalStateException.class);

        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C7-5：delta 非 ±1 由底座拒绝（消费者不得自行放行）")
    void invalidPayloadIsRejectedByCounter() throws Exception {
        counterFailure.set(new IllegalArgumentException("bad event"));

        assertThatThrownBy(() -> invoke(records(raw(11L, 2, 1))))
                .as("delta=2 不是合法增量，必须被拒绝而不是按 2 加")
                .isInstanceOf(RuntimeException.class);
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C7-6：空批直接返回，不 ack（没有 offset 可确认）")
    void emptyBatchDoesNotAck() throws Exception {
        invoke(new ArrayList<>());

        assertThat(invocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C7-7：组名独立，不复用弹幕组")
    void groupIdIsIndependent() throws Exception {
        Annotation annotation = listener.getAnnotation(listenerAnnotationClass());
        String[] topics = (String[]) annotation.getClass().getMethod("topics").invoke(annotation);
        String groupId = (String) annotation.getClass().getMethod("groupId").invoke(annotation);

        assertThat(topics).containsExactly(TOPIC);
        assertThat(groupId)
                .as("与弹幕组同组会互相分走分区；必须是独立组或引用独立占位符")
                .contains("like-count")
                .doesNotContain("danmaku");
    }

    @Test
    @DisplayName("C7-8：消费端不注入跨服务客户端 / 通知服务")
    void consumerHasNoCrossServiceDependency() {
        assertThat(allFieldTypes(consumer.getClass()))
                .as("消费热路径不许 Feign、不许发通知；结构上就该做不到")
                .noneMatch(type -> type.getSimpleName().contains("FeignClient"))
                .noneMatch(type -> type.getSimpleName().contains("NotificationService"))
                .noneMatch(type -> type.getSimpleName().contains("Broadcaster"));
    }

    // ------------------------------------------------------------------

    private void invoke(List<Object> records) {
        Object ack = ackProxy();
        try {
            listener.invoke(consumer, records, ack);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        } catch (InvocationTargetException e) {
            Throwable target = e.getTargetException();
            if (target instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new AssertionError(target);
        }
    }

    private Object ackProxy() {
        Class<?> ackType;
        try {
            ackType = Class.forName(ACK_CLASS);
        } catch (ClassNotFoundException e) {
            throw new AssertionError("content-service 缺少 spring-kafka 依赖（T1），"
                    + "Acknowledgment 不存在", e);
        }
        return Proxy.newProxyInstance(ackType.getClassLoader(), new Class<?>[]{ackType},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("acknowledge".equals(name)) {
                        ackCount.incrementAndGet();
                        return null;
                    }
                    if ("toString".equals(name)) {
                        return "RecordingAck";
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    return null;
                });
    }

    private List<Invocation> invocations() {
        return new ArrayList<>(mockingDetails(counterMock).getInvocations());
    }

    private Object findConsumer() {
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type;
            try {
                type = context.getType(name);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (type != null && CONSUMER_CLASS.equals(type.getName())) {
                return context.getBean(name);
            }
        }
        fail("尚未实现：" + CONSUMER_CLASS + "（T8 的点赞计数消费者）");
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Annotation> listenerAnnotationClass() throws Exception {
        return (Class<? extends Annotation>) Class.forName(LISTENER_ANNOTATION);
    }

    private static Method findBatchListener(Class<?> type) throws Exception {
        Class<? extends Annotation> annotationType = listenerAnnotationClass();
        for (Class<?> current = type; current != null && current != Object.class;
                current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(annotationType)) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 2 && List.class.isAssignableFrom(params[0])) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        fail("未找到批量监听方法，签名应为 (List<ConsumerRecord<String,String>>, Acknowledgment)");
        return null;
    }

    private static void replaceCounterField(Object bean, Object replacement) {
        for (Class<?> type = bean.getClass(); type != null && type != Object.class;
                type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (COUNTER_CLASS.equals(field.getType().getName())) {
                    field.setAccessible(true);
                    try {
                        field.set(bean, replacement);
                    } catch (IllegalAccessException e) {
                        throw new AssertionError(e);
                    }
                    return;
                }
            }
        }
        fail("消费者未持有 " + COUNTER_CLASS + " 字段，无法注入测试替身");
    }

    private static List<Class<?>> allFieldTypes(Class<?> type) {
        List<Class<?>> types = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class;
                current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                types.add(field.getType());
            }
        }
        return types;
    }

    private static List<Object> records(String... values) throws Exception {
        Class<?> recordType = Class.forName(RECORD_CLASS);
        Constructor<?> constructor = recordType.getConstructor(
                String.class, int.class, long.class, Object.class, Object.class);
        List<Object> records = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            records.add(constructor.newInstance(TOPIC, 0, (long) i,
                    String.valueOf(CONTENT_ID), values[i]));
        }
        return records;
    }

    /** 手写 JSON：坏消息与边界值不能依赖编码器生成 */
    private static String raw(long eventId, int delta, int version) {
        return "{\"eventId\":\"" + eventId + "\",\"contentId\":\"" + CONTENT_ID + "\","
                + "\"userId\":\"7\",\"delta\":" + delta + ","
                + "\"occurredAt\":1730000000000,\"version\":" + version + "}";
    }
}
