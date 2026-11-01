package com.codemark.interaction.notification;

import com.codemark.interaction.service.NotificationService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.Invocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mockingDetails;

/**
 * Day33 通道 B：通知消费者（红测试）。
 *
 * <p>Seam：容器里的 {@code NotificationEventConsumer} 批量监听方法。
 * 与 Day32 的弹幕消费者同构：先用反射定位，实现未落地时仍可编译。</p>
 *
 * <p>Oracle：§2 B19–B26。要点是「校验在前、落库在后、成功才 ack」：
 * 未知 type / 空文案 / 非法 receiver 都是坏消息，必须抛出去而不是写进库；
 * 重复投递交给 5 列唯一索引吸收，消费者不做应用层判重。</p>
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
class NotificationEventConsumerRedTest {

    private static final String CONSUMER_CLASS =
            "com.codemark.interaction.messaging.NotificationEventConsumer";
    private static final String TOPIC = "codemark.notification";
    private static final long RECEIVER = 7L;

    @Autowired
    private org.springframework.context.ApplicationContext context;

    private Object consumer;
    private Method listener;
    private NotificationService notificationService;
    private AtomicInteger ackCount;

    @BeforeEach
    void setUp() throws Exception {
        consumer = findConsumer();
        listener = findBatchListener(consumer.getClass());
        notificationService = Mockito.mock(NotificationService.class);
        replaceNotificationField(consumer, notificationService);
        ackCount = new AtomicInteger();
    }

    @Test
    @DisplayName("C10-1：一批两条 → writeNotification 两次，ack 一次")
    void successPathWritesThenAcks() {
        invoke(records(valid(11L, 1, "赞了你的内容"), valid(12L, 2, "评论了你的内容：你好")));

        assertThat(writeInvocations()).hasSize(2);
        assertThat(ackCount.get()).isEqualTo(1);
        assertThat((Object) writeInvocations().get(0).getArgument(0)).isEqualTo(RECEIVER);
        assertThat((Object) writeInvocations().get(0).getArgument(2)).isEqualTo(1);
        assertThat((Object) writeInvocations().get(1).getArgument(4))
                .as("评论通知的 bizSubId 必须是 commentId")
                .isEqualTo(0L);
    }

    @Test
    @DisplayName("C10-2：重复投递仍逐条落库，幂等由唯一索引吸收（消费者不自己判重）")
    void duplicatesAreDelegatedToUniqueIndex() {
        invoke(records(valid(11L, 1, "赞了你的内容"), valid(11L, 1, "赞了你的内容")));

        assertThat(writeInvocations())
                .as("应用层判重是 TOCTOU；正确性在 uk_receiver_type_biz_actor")
                .hasSize(2);
        assertThat(ackCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("C10-3：坏 JSON 抛异常，不落库、不 ack")
    void malformedJsonThrows() {
        assertThatThrownBy(() -> invoke(records("not-a-json")))
                .isInstanceOf(RuntimeException.class);

        assertThat(writeInvocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C10-4：未知 type 抛异常，不把非法值写进库")
    void unknownTypeIsRejected() {
        assertThatThrownBy(() -> invoke(records(valid(11L, 99, "x"))))
                .isInstanceOf(RuntimeException.class);

        assertThat(writeInvocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C10-5：content 为空 / 超 255、receiver<=0 一律拒绝")
    void invalidContentAndReceiverAreRejected() {
        assertThatThrownBy(() -> invoke(records(raw(11L, 1, "   ", RECEIVER))))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> invoke(records(raw(11L, 1, repeat("a", 300), RECEIVER))))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> invoke(records(raw(11L, 1, "x", 0L))))
                .isInstanceOf(RuntimeException.class);

        assertThat(writeInvocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C10-6：空批直接返回，不 ack")
    void emptyBatchDoesNotAck() {
        invoke(List.of());

        assertThat(writeInvocations()).isEmpty();
        assertThat(ackCount.get()).isZero();
    }

    @Test
    @DisplayName("C10-7：通知组独立，既不等于弹幕组也不等于点赞计数组")
    void groupIdIsIndependent() {
        KafkaListener annotation = listener.getAnnotation(KafkaListener.class);

        assertThat(annotation.topics()).containsExactly(TOPIC);
        assertThat(annotation.groupId())
                .contains("notification")
                .doesNotContain("danmaku")
                .doesNotContain("like-count");
    }

    @Test
    @DisplayName("C10-8：消费者不注入内容服务客户端 / 评论表 / 通知组装器")
    void consumerHasNoCrossServiceDependency() {
        assertThat(allFieldTypes(consumer.getClass()))
                .as("文案与接收人都在发布时定稿，消费端不该再查评论表或内容作者")
                .noneMatch(type -> type.getSimpleName().contains("FeignClient"))
                .noneMatch(type -> type.getSimpleName().contains("ContentCommentMapper"))
                .noneMatch(type -> type.getSimpleName().contains("NotificationAssembler"));
    }

    // ------------------------------------------------------------------

    private void invoke(List<ConsumerRecord<String, String>> records) {
        Acknowledgment ack = ackCount::incrementAndGet;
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

    private List<Invocation> writeInvocations() {
        List<Invocation> writes = new ArrayList<>();
        for (Invocation invocation : mockingDetails(notificationService).getInvocations()) {
            if ("writeNotification".equals(invocation.getMethod().getName())) {
                writes.add(invocation);
            }
        }
        return writes;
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
        fail("尚未实现：" + CONSUMER_CLASS + "（T10 的通知消费者）");
        return null;
    }

    private static Method findBatchListener(Class<?> type) {
        for (Class<?> current = type; current != null && current != Object.class;
                current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(KafkaListener.class)) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 2
                        && List.class.isAssignableFrom(params[0])
                        && Acknowledgment.class.isAssignableFrom(params[1])) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        fail("未找到批量监听方法，签名应为 (List<ConsumerRecord<String,String>>, Acknowledgment)");
        return null;
    }

    private static void replaceNotificationField(Object bean, NotificationService replacement) {
        for (Class<?> type = bean.getClass(); type != null && type != Object.class;
                type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (NotificationService.class.isAssignableFrom(field.getType())) {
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
        fail("消费者未持有 NotificationService 字段，无法注入测试替身");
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

    private static List<ConsumerRecord<String, String>> records(String... values) {
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            records.add(new ConsumerRecord<>(TOPIC, 0, i, String.valueOf(RECEIVER), values[i]));
        }
        return records;
    }

    private static String valid(long eventId, int type, String content) {
        return raw(eventId, type, content, RECEIVER);
    }

    /** 手写 JSON：坏消息与边界值不能依赖编码器生成 */
    private static String raw(long eventId, int type, String content, long receiver) {
        return "{\"eventId\":\"" + eventId + "\",\"receiverId\":\"" + receiver + "\","
                + "\"actorId\":\"8\",\"type\":" + type + ","
                + "\"relatedId\":\"500\",\"bizSubId\":\"0\","
                + "\"content\":\"" + content + "\","
                + "\"occurredAt\":1730000000000,\"version\":1}";
    }

    private static String repeat(String token, int times) {
        return token.repeat(times);
    }
}
