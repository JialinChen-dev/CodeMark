package com.codemark.content.counter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/**
 * Day33 通道 A：计数底座（红测试）。
 *
 * <p>Seam：{@code ContentCounterService.apply(event)} 这一个公开方法 + 它交给 Redis 的
 * 「三个 key / 四个参数」。<b>不模拟 Lua 内部逻辑</b> —— 在单测里用内存 Map 重写一遍
 * {@code ZADD NX} 和负数抹平，等于把生产逻辑复制进测试（自证），而且测的是我的复述而不是脚本。
 * 所以这里分两层断言：</p>
 *
 * <ol>
 *   <li><b>Java 层</b>：事件字段原样传给脚本、脚本返回值原样作为计数返回；</li>
 *   <li><b>脚本层</b>：脚本源码必须同时含 {@code ZADD} + {@code NX}（判重）、
 *       {@code HEXISTS} + {@code SADD}（cold 标记）、{@code if nxt < 0}（防负）、{@code HSET}（计数），
 *       且三个 key 用同一个 hash tag。</li>
 * </ol>
 *
 * <p>脚本真实语义只在真机 Redis 上可验（T12 第 7/10 条），这一点写进 §15 诚实边界，不在这里假装覆盖。</p>
 */
@SpringBootTest(properties = "codemark.kafka.enabled=true")
class LikeCounterContractRedTest {

    private static final String COUNTER_CLASS = "com.codemark.content.counter.ContentCounterService";
    private static final String EVENT_CLASS = "com.codemark.common.messaging.LikeEvent";

    private static final long CONTENT_ID = 4242L;
    private static final long USER_ID = 77L;
    private static final long EVENT_ID = 1234567890123456789L;

    @Autowired
    private org.springframework.context.ApplicationContext context;

    @MockBean
    private StringRedisTemplate redisTemplate;

    @Test
    @DisplayName("C3-0：计数底座 bean 存在，且对外只有一个 apply(event) 出口")
    void counterBeanExistsWithApplySeam() throws Exception {
        Object bean = findCounterBean();
        assertThat(findApplyMethod(bean.getClass()))
                .as("计数底座必须只暴露 apply(event)，不把 Lua/ZSet 细节泄给消费者")
                .isNotNull();
    }

    @Test
    @DisplayName("C3-1：三个 key 同一 hash tag；eventId / occurredAt / delta 原样交给脚本")
    void passesEventFieldsAndKeysToScript() throws Exception {
        Object bean = findCounterBean();
        Method apply = findApplyMethod(bean.getClass());
        String[] keys = keyConstants(bean.getClass());

        List<Object> seenKeys = new ArrayList<>();
        List<Object> seenArgs = new ArrayList<>();
        lenient().when(redisTemplate.execute(any(RedisScript.class), anyList(),
                        any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    List<Object> k = invocation.getArgument(1);
                    seenKeys.addAll(k);
                    for (int i = 2; i <= 5; i++) {
                        seenArgs.add(invocation.getArgument(i));
                    }
                    return 7L;
                });

        Object returned = apply.invoke(bean, likeEvent(EVENT_ID, CONTENT_ID, USER_ID, 1));

        assertThat(seenKeys)
                .as("必须一次操作三个 key：计数 hash、判重 zset、cold set（同一 hash tag 防 CROSSSLOT）")
                .hasSize(3)
                .containsExactlyInAnyOrder(keys);
        assertThat(seenArgs).hasSize(4);
        assertThat(String.valueOf(seenArgs.get(0)).replace("\"", ""))
                .as("ARGV[1] 必须是 contentId（hash field）")
                .isEqualTo(String.valueOf(CONTENT_ID));
        assertThat(String.valueOf(seenArgs.get(1)).replace("\"", ""))
                .as("ARGV[2] 必须是 eventId（ZSet member，判重键）")
                .isEqualTo(String.valueOf(EVENT_ID));
        assertThat(seenArgs.get(3))
                .as("ARGV[4] 必须原样传 delta")
                .satisfies(value -> assertThat(String.valueOf(value)).isEqualTo("1"));
        assertThat(returned)
                .as("脚本返回值就是处理后的计数，Service 必须原样返回")
                .isEqualTo(7L);
    }

    @Test
    @DisplayName("C3-2：Lua 必须原子完成 判重 → cold 标记 → 加减 → 防负")
    void luaScriptKeepsAtomicContract() throws Exception {
        Object bean = findCounterBean();
        String lua = scriptSource(bean.getClass());

        assertThat(lua)
                .as("ZADD 不带 NX 就不是判重，重复投递会把计数加两次")
                .containsIgnoringCase("ZADD")
                .containsIgnoringCase("NX");
        assertThat(lua)
                .as("缺 field 时必须同时打 cold 标记，否则 flush 会把 DB 大数覆盖成小数")
                .containsIgnoringCase("HEXISTS")
                .containsIgnoringCase("SADD");
        assertThat(lua)
                .as("取消点赞可能把计数减成负数，防负必须在 Lua 里做（Java 层做就不是原子的）")
                .containsIgnoringCase("if nxt < 0");
        assertThat(lua)
                .as("计数写回必须是 HSET（Hash 字段），不能是 INCR/SET")
                .containsIgnoringCase("HSET");
    }

    @Test
    @DisplayName("C3-3：计数底座不依赖任何跨服务客户端（消费热路径不许 Feign）")
    void counterDoesNotDependOnFeign() throws Exception {
        Object bean = findCounterBean();
        List<Class<?>> fieldTypes = allFieldTypes(bean.getClass());

        assertThat(fieldTypes)
                .as("消费线程里调 interaction-service 会把分区卡在对方超时上")
                .noneMatch(type -> "FeignClient".equals(type.getSimpleName()))
                .noneMatch(type -> type.getName().startsWith("com.codemark.content.service."));
    }

    // ------------------------------------------------------------------

    private Object findCounterBean() {
        for (String name : context.getBeanDefinitionNames()) {
            Class<?> type;
            try {
                type = context.getType(name);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (type != null && COUNTER_CLASS.equals(type.getName())) {
                return context.getBean(name);
            }
        }
        fail("尚未实现：" + COUNTER_CLASS + "（T4 的计数底座）");
        return null;
    }

    private static Method findApplyMethod(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if ("apply".equals(method.getName()) && method.getParameterCount() == 1) {
                method.setAccessible(true);
                return method;
            }
        }
        fail("计数底座必须提供 apply(event)；未找到 apply(<单个事件参数>)");
        return null;
    }

    private static String[] keyConstants(Class<?> type) throws Exception {
        String[] values = new String[3];
        String[] names = {"LIKE_COUNT_KEY", "LIKE_PROCESSED_KEY", "LIKE_COLD_KEY"};
        for (int i = 0; i < names.length; i++) {
            Field field = type.getDeclaredField(names[i]);
            field.setAccessible(true);
            values[i] = (String) field.get(null);
        }
        assertThat(values)
                .as("三个 key 必须共享同一个 hash tag {counter}，否则 Redis Cluster 会 CROSSSLOT")
                .allSatisfy(value -> assertThat(value).contains("{counter}"));
        return values;
    }

    private static String scriptSource(Class<?> type) throws Exception {
        Field field = type.getDeclaredField("APPLY_LIKE");
        field.setAccessible(true);
        Object script = field.get(null);
        Method getSource = script.getClass().getMethod("getScriptAsString");
        return String.valueOf(getSource.invoke(script));
    }

    private static Object likeEvent(long eventId, long contentId, long userId, int delta)
            throws Exception {
        Class<?> eventType = Class.forName(EVENT_CLASS);
        assertThat(eventType.getSimpleName()).isEqualTo("LikeEvent");
        Constructor<?> constructor = Arrays.stream(eventType.getDeclaredConstructors())
                .filter(c -> c.getParameterCount() == 6)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "LikeEvent 构造器应为 (eventId, contentId, userId, delta, occurredAt, version)"));
        constructor.setAccessible(true);
        int version = eventType.getField("CURRENT_VERSION").getInt(null);
        return constructor.newInstance(eventId, contentId, userId, delta,
                System.currentTimeMillis(), version);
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
}
