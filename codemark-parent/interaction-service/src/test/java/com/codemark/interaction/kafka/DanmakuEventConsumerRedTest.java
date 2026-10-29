package com.codemark.interaction.kafka;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.interaction.config.KafkaTopicConfig;
import com.codemark.interaction.entity.Danmaku;
import com.codemark.interaction.mapper.DanmakuMapper;
import com.codemark.interaction.messaging.DanmakuEvent;
import com.codemark.interaction.service.DanmakuService;
import com.codemark.interaction.ws.DanmakuBroadcaster;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.test.util.AopTestUtils;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Day32 消费者主方法（红测试）。
 *
 * <p>Seam：Spring 容器里的 {@code DanmakuEventConsumer} bean 上带 {@code @KafkaListener}
 * 的方法（签名约定 {@code List<ConsumerRecord<String,String>>, Acknowledgment}）。
 * 用反射查找，实现未落地时测试仍可编译，红灯原因明确。</p>
 *
 * <p>Oracle 来源：Day32 任务分解 §T4 与教学页块 D ——
 * 解析→校验→批量落库→提交，顺序固定；异常不被吞；不广播、不查 content；
 * topic 引用常量；提交权在业务代码（MANUAL）。</p>
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
class DanmakuEventConsumerRedTest {

    private static final String CONSUMER_CLASS = "com.codemark.interaction.messaging.DanmakuEventConsumer";
    private static final long CONTENT_ID = 700L;
    private static final long MSG_ID = 1234567890123456789L;
    private static final LocalDateTime SENT_AT = LocalDateTime.of(2026, 10, 24, 12, 0, 0);

    @Autowired
    private ApplicationContext context;

    private Object consumer;
    private Object consumerTarget;
    private Class<?> consumerType;
    private Method listener;
    private RecordingMapper mapper;
    private RecordingAck ack;
    private List<String> sequence;

    @BeforeEach
    void setUp() {
        consumer = findConsumer();
        consumerTarget = AopTestUtils.getUltimateTargetObject(consumer);
        consumerType = consumerTarget.getClass();
        listener = findListener(consumerType);
        sequence = new ArrayList<>();
        mapper = new RecordingMapper(sequence);
        ack = new RecordingAck(sequence);
        replaceMapperField(consumerTarget, mapper.proxy());
    }

    @Test
    @DisplayName("C4-1：一批两条全部落库，提交恰好一次，且 insert 在 ack 之前")
    void successPathInsertsWholeBatchBeforeAck() {
        invoke(records(valid(MSG_ID, "第一条"), valid(MSG_ID + 1, "第二条")));

        assertThat(mapper.batches).hasSize(1);
        assertThat(mapper.batches.get(0)).hasSize(2);

        Danmaku first = mapper.batches.get(0).get(0);
        assertThat(first.getId()).as("落库主键必须就是消息里的 msgId").isEqualTo(MSG_ID);
        assertThat(first.getContentId()).isEqualTo(CONTENT_ID);
        assertThat(first.getText()).isEqualTo("第一条");
        assertThat(first.getPlayTime()).isEqualByComparingTo("12.35");
        assertThat(first.getCreatedAt()).as("created_at 必须用发送时间").isEqualTo(SENT_AT);
        assertThat(first.getUpdatedAt()).as("updated_at 与 created_at 同源").isEqualTo(SENT_AT);

        assertThat(sequence).as("顺序必须是先落库、再提交 offset").containsExactly("insert", "ack");
        assertThat(ack.count).isEqualTo(1);
    }

    @Test
    @DisplayName("C6-1：落库抛异常时不提交 offset（故障注入）")
    void insertFailureDoesNotAcknowledge() {
        mapper.failure = new IllegalStateException("db down");

        assertThatThrownBy(() -> invoke(records(valid(MSG_ID, "会失败的一条"))))
                .isInstanceOf(IllegalStateException.class);

        assertThat(sequence).containsExactly("insert");
        assertThat(ack.count).isZero();
    }

    @Test
    @DisplayName("C7-1：坏 JSON 抛异常，不吞、不落库、不提交")
    void malformedMessageThrowsWithoutInsertOrAck() {
        assertThatThrownBy(() -> invoke(records("not-a-json")))
                .isInstanceOf(RuntimeException.class);

        assertThat(mapper.batches).isEmpty();
        assertThat(ack.count).isZero();
    }

    @Test
    @DisplayName("C8-1：版本不认识时拒绝处理，不落库、不提交")
    void unknownVersionThrowsWithoutInsertOrAck() {
        assertThatThrownBy(() -> invoke(records(raw(MSG_ID, "未来版本", 999))))
                .isInstanceOf(RuntimeException.class);

        assertThat(mapper.batches).isEmpty();
        assertThat(ack.count).isZero();
    }

    @Test
    @DisplayName("C8-2：消费端必须重新校验（text 为空时拒绝，不能写脏数据）")
    void nullTextThrowsWithoutInsert() {
        assertThatThrownBy(() -> invoke(records(raw(MSG_ID, null, DanmakuEvent.CURRENT_VERSION))))
                .isInstanceOf(RuntimeException.class);

        assertThat(mapper.batches).isEmpty();
        assertThat(ack.count).isZero();
    }

    @Test
    @DisplayName("C5-1：整批都是重复（影响行数 0）仍提交，并留下 warn 线索")
    void allDuplicatesStillAckAndWarn() {
        mapper.affectedRows = 0;
        Logger consumerLogger = (Logger) LoggerFactory.getLogger(consumerType);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        consumerLogger.addAppender(appender);
        try {
            invoke(records(valid(MSG_ID, "重复一"), valid(MSG_ID + 1, "重复二")));
        } finally {
            consumerLogger.detachAppender(appender);
        }

        assertThat(sequence).containsExactly("insert", "ack");
        assertThat(ack.count).isEqualTo(1);
        assertThat(appender.list)
                .as("整批重复不正常，必须有 warn 线索（幂等会掩盖真实故障）")
                .anySatisfy(logged -> {
                    assertThat(logged.getLevel()).isEqualTo(Level.WARN);
                    assertThat(logged.getFormattedMessage())
                            .as("线索要能直接指向幂等，否则任意一条无关 warn 都能让这条用例变绿")
                            .contains("幂等");
                });
    }

    @Test
    @DisplayName("C11-1：topic 引用常量、groupId 单一来源、不指定专用 containerFactory")
    void listenerWiringComesFromConstantsAndBootDefaults() {
        KafkaListener annotation = listener.getAnnotation(KafkaListener.class);

        assertThat(annotation.topics()).containsExactly(KafkaTopicConfig.TOPIC_DANMAKU);
        assertThat(annotation.containerFactory())
                .as("已拍板用 Boot 全局 listener 配置：留空或显式引用默认 factory，不得建专用 factory")
                .isIn("", "kafkaListenerContainerFactory");
        assertThat(annotation.groupId())
                .as("groupId 要么留给 spring.kafka.consumer.group-id，要么引用同一占位符；禁止字面量")
                .isIn("", "${spring.kafka.consumer.group-id}");
    }

    @Test
    @DisplayName("C9-1：消费端不持有广播器 / 发送链路依赖（广播仍在发送侧）")
    void consumerDoesNotDependOnBroadcastOrSendPath() {
        Set<Class<?>> fieldTypes = allFieldTypes(consumerType);

        assertThat(fieldTypes).noneMatch(DanmakuBroadcaster.class::isAssignableFrom);
        assertThat(fieldTypes).noneMatch(ContentFeignClient.class::isAssignableFrom);
        assertThat(fieldTypes).noneMatch(DanmakuService.class::isAssignableFrom);
    }

    private void invoke(List<ConsumerRecord<String, String>> records) {
        try {
            listener.invoke(consumerTarget, records, ack);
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
        fail("尚未实现：" + CONSUMER_CLASS + "（codemark.kafka.enabled=true 时应装配）");
        return null;
    }

    private static Method findListener(Class<?> type) {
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

    private static void replaceMapperField(Object bean, DanmakuMapper proxy) {
        for (Class<?> type = bean.getClass(); type != null && type != Object.class;
                type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (DanmakuMapper.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    try {
                        field.set(bean, proxy);
                    } catch (IllegalAccessException e) {
                        throw new AssertionError(e);
                    }
                    return;
                }
            }
        }
        fail("消费者未持有 DanmakuMapper 字段，无法注入测试替身");
    }

    private static Set<Class<?>> allFieldTypes(Class<?> type) {
        Set<Class<?>> types = new HashSet<>();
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
            records.add(new ConsumerRecord<>(KafkaTopicConfig.TOPIC_DANMAKU, 0, i,
                    String.valueOf(CONTENT_ID), values[i]));
        }
        return records;
    }

    private static String valid(long msgId, String text) {
        return raw(msgId, text, DanmakuEvent.CURRENT_VERSION);
    }

    /** 手写 JSON 而不是复用 Codec：坏消息/未来版本不能依赖编码器自身来造 */
    private static String raw(long msgId, String text, int version) {
        String textJson = text == null ? "null" : "\"" + text + "\"";
        return "{\"msgId\":\"" + msgId + "\",\"contentId\":\"" + CONTENT_ID + "\",\"userId\":\"7\","
                + "\"text\":" + textJson + ",\"playTime\":12.35,\"color\":\"#FFFFFF\",\"mode\":1,"
                + "\"sentAt\":\"2026-10-24T12:00:00\",\"version\":" + version + "}";
    }

    /** 只允许 insertIgnoreDuplicate；其它 mapper 方法一被调用就立刻暴露实现走偏 */
    private static final class RecordingMapper {

        private final List<String> sequence;
        private final List<List<Danmaku>> batches = new ArrayList<>();
        private int affectedRows = -1;
        private RuntimeException failure;

        private RecordingMapper(List<String> sequence) {
            this.sequence = sequence;
        }

        private DanmakuMapper proxy() {
            return (DanmakuMapper) Proxy.newProxyInstance(
                    DanmakuMapper.class.getClassLoader(),
                    new Class<?>[]{DanmakuMapper.class},
                    (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "toString" -> "RecordingDanmakuMapper";
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "equals" -> proxy == args[0];
                                default -> null;
                            };
                        }
                        if (!"insertIgnoreDuplicate".equals(method.getName())) {
                            throw new AssertionError(
                                    "消费者不应调用 DanmakuMapper." + method.getName());
                        }
                        sequence.add("insert");
                        @SuppressWarnings("unchecked")
                        List<Danmaku> rows = List.copyOf((List<Danmaku>) args[0]);
                        batches.add(rows);
                        if (failure != null) {
                            throw failure;
                        }
                        return affectedRows < 0 ? rows.size() : affectedRows;
                    });
        }
    }

    private static final class RecordingAck implements Acknowledgment {

        private final List<String> sequence;
        private int count;

        private RecordingAck(List<String> sequence) {
            this.sequence = sequence;
        }

        @Override
        public void acknowledge() {
            sequence.add("ack");
            count++;
        }
    }
}
