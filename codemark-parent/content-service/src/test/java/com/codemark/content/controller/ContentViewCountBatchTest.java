package com.codemark.content.controller;

import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import com.codemark.content.cache.CacheLookup;
import com.codemark.content.cache.ContentDetailCache;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.context.TestPropertySource;
import org.springframework.util.ReflectionUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T1 验收：浏览量改为 Redis 计数 + 定时批量落库。
 *
 * <p>Seam：HTTP 详情接口 + H2 真库 + {@link StringRedisTemplate} 的 Hash 计数。
 * 新 API 尚未存在，所有对浏览量计数组件的引用都走反射，测试保持可编译。</p>
 *
 * <p>Oracle 来自验收契约（不是实现）：并发下 Redis <code>HINCRBY</code> 原子、不丢更新；
 * Redis 不可用时回退 DB、不丢浏览量；不做 viewId 去重，重复详情读取按次数计数；
 * flush 前 DB 不被逐次改写、flush 后追平。测试中的 1000 / 1005 是人工给定的种子值。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "codemark.cache.content.view-flush-interval-ms=3600000",
        "codemark.cache.content.view-flush-initial-delay-ms=3600000"
})
class ContentViewCountBatchTest {

    private static final Long CONTENT_ID = 301L;
    private static final int SEED_VIEW_COUNT = 1000;
    private static final int REDIS_DOWN_REQUESTS = 5;
    private static final int CONCURRENT_REQUESTS = 10;
    private static final String VIEW_HASH_KEY = "codemark:content:view:count";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationContext context;

    @MockBean
    private UserFeignClient userFeignClient;

    @MockBean
    private InteractionFeignClient interactionFeignClient;

    /** 强制详情走回源路径，避免 L1/L2 缓存干扰浏览量断言 */
    @MockBean
    private ContentDetailCache cache;

    /** 只替代 Redis 客户端，不替代浏览量计数组件本身 */
    @MockBean
    private StringRedisTemplate redisTemplate;

    private HashOperations<String, Object, Object> hashOps;

    /** 用内存 Map 模拟 Redis Hash；key 统一转字符串，兼容 Long/String 两种 field 写法 */
    private final Map<Object, Object> pending = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() {
        cleanAndSeed();
        stubFeign();
        stubRedisHash();
        lenient().when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(CacheLookup.miss());
    }

    // ============================================================
    // B5：不做 viewId 去重，重复详情读取按次数计数
    // ============================================================

    @Test
    @DisplayName("T1/B5：不做 viewId 去重，两次详情读按两次计数")
    void duplicateReadsCountTwiceWithoutViewId() throws Exception {
        int first = readViewCount();
        int second = readViewCount();

        verify(hashOps, times(2)).increment(eq(VIEW_HASH_KEY), any(), eq(1L));
        assertThat(second)
                .as("两次详情读取应各计一次；当前实现没有走 Redis 计数")
                .isGreaterThan(first);
        assertThat(toLong(pending.get(String.valueOf(CONTENT_ID))))
                .as("不做 viewId 去重，重复读按次数累加")
                .isEqualTo(SEED_VIEW_COUNT + 2L);
    }

    // ============================================================
    // B5：请求路径不得逐次写 DB
    // ============================================================

    @Test
    @DisplayName("T1/B5：连续 5 次详情读，flush 前 DB 的 view_count 不得变化")
    void detailReadsDoNotWriteDbPerRequest() throws Exception {
        for (int i = 0; i < 5; i++) {
            readViewCount();
        }

        assertThat(dbViewCountChangedWithin(600))
                .as("当前实现每次读都异步 UPDATE content.view_count；T1 应先在 Redis 累积、由 flush 批量落库")
                .isFalse();
    }

    // ============================================================
    // B5：flush 把 Redis 累积值批量写回 DB
    // ============================================================

    @Test
    @DisplayName("T1/B5：定时 flush 后 DB 追平 5 次浏览，重复 flush 不双加")
    void flushPersistsPendingCounts() throws Exception {
        for (int i = 0; i < 5; i++) {
            readViewCount();
        }

        Object viewCountBean = findViewCountBean();
        assertThat(viewCountBean)
                .as("T1 未实现：找不到浏览量计数 bean")
                .isNotNull();

        Method flush = findScheduledFlushMethod(AopUtils.getTargetClass(viewCountBean));
        assertThat(flush)
                .as("浏览量计数 bean 缺少 @Scheduled flush 方法")
                .isNotNull();

        // 代理 bean 用 target 调，避免 JDK 动态代理找不到实现类方法
        Object target = AopProxyUtils.getSingletonTarget(viewCountBean);
        Object instance = target == null ? viewCountBean : target;
        ReflectionTestUtils.invokeMethod(instance, flush.getName());

        awaitDbViewCount(SEED_VIEW_COUNT + 5, 2000);
        assertThat(dbViewCount())
                .as("flush 未把 5 次浏览写回 DB")
                .isEqualTo(SEED_VIEW_COUNT + 5);

        ReflectionTestUtils.invokeMethod(instance, flush.getName());
        assertThat(dbViewCount())
                .as("绝对计数 + 只增不减：重复 flush 不能双加")
                .isEqualTo(SEED_VIEW_COUNT + 5);
    }

    // ============================================================
    // B7：Redis 宕机时回退 DB，浏览量不丢
    // ============================================================

    @Test
    @DisplayName("T1/B7：Redis 宕机 5 次读全部回退 DB，响应与 DB 都精确 +5")
    void redisDownReadsFallBackToDbWithoutLosingViews() throws Exception {
        // Redis 整体不可用：第一次读计数就失败，不能只让 increment 失败而 get 仍返回旧值
        lenient().doThrow(new org.springframework.data.redis.RedisConnectionFailureException("redis down"))
                .when(hashOps).get(anyString(), any());

        for (int i = 0; i < REDIS_DOWN_REQUESTS; i++) {
            assertThat(readViewCount())
                    .as("Redis 宕机时第 %d 次读的响应也必须递增", i + 1)
                    .isEqualTo(SEED_VIEW_COUNT + i + 1);
        }

        verify(hashOps, org.mockito.Mockito.atLeastOnce()).get(eq(VIEW_HASH_KEY), any());
        awaitDbViewCount(SEED_VIEW_COUNT + REDIS_DOWN_REQUESTS, 3000);
        assertThat(dbViewCount())
                .as("Redis 宕机期间每次读取都必须回退 DB 自增，不能丢浏览量")
                .isEqualTo(SEED_VIEW_COUNT + REDIS_DOWN_REQUESTS);
    }

    // ============================================================
    // B7：Redis 恢复后低于 DB 基线，用 DB 基线重建再 +1
    // ============================================================

    @Test
    @DisplayName("T1/B7：Redis 恢复但计数落后于 DB 时，不丢宕机期间的浏览")
    void redisRecoveryReconcilesWithDbBase() throws Exception {
        AtomicInteger getCalls = new AtomicInteger();
        lenient().doAnswer(invocation -> {
            if (getCalls.getAndIncrement() == 0) {
                throw new org.springframework.data.redis.RedisConnectionFailureException("redis down");
            }
            return (long) SEED_VIEW_COUNT; // Redis 恢复后仍是宕机前的旧值
        }).when(hashOps).get(anyString(), any());

        lenient().when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    long base = Long.parseLong(String.valueOf((Object) invocation.getArgument(3)));
                    long next = base + 1;
                    pending.put(String.valueOf(CONTENT_ID), next);
                    return next;
                });

        int first = readViewCount();   // Redis 宕机：DB 1001，响应 1001
        int second = readViewCount();  // Redis 恢复：基线重建到 1001，再 +1 = 1002

        assertThat(first).isEqualTo(SEED_VIEW_COUNT + 1);
        assertThat(second).isEqualTo(SEED_VIEW_COUNT + 2);
        assertThat(dbViewCount())
                .as("重建只写 Redis；DB 等 flush，不能在请求线程里追写")
                .isEqualTo(SEED_VIEW_COUNT + 1);
    }

    // ============================================================
    // B5：并发下 Redis 计数不丢更新
    // ============================================================

    @Test
    @DisplayName("T1/B5：10 个并发详情读，Redis 计数精确 +10")
    void concurrentReadsDoNotLoseUpdates() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    MvcResult result = mockMvc.perform(get("/api/content/contents/" + CONTENT_ID))
                            .andExpect(status().isOk())
                            .andReturn();
                    Number value = JsonPath.read(result.getResponse().getContentAsString(), "$.data.viewCount");
                    return value.intValue();
                }));
            }
            start.countDown();

            for (Future<Integer> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS))
                        .as("并发读的响应必须是成功请求（响应值本身允许并发乱序）")
                        .isGreaterThanOrEqualTo(SEED_VIEW_COUNT);
            }
        } finally {
            pool.shutdownNow();
        }

        verify(hashOps, times(CONCURRENT_REQUESTS)).increment(eq(VIEW_HASH_KEY), any(), eq(1L));
        assertThat(toLong(pending.get(String.valueOf(CONTENT_ID))))
                .as("HINCRBY 原子；10 个并发读不能丢任何一次更新")
                .isEqualTo(SEED_VIEW_COUNT + CONCURRENT_REQUESTS);
    }

    // ============================================================
    // B5：flush 必须由定时任务触发，而不是只有手动方法
    // ============================================================

    @Test
    @DisplayName("T1/B5：浏览量 flush 已装配为 @Scheduled 任务")
    void flushIsWiredToScheduler() {
        boolean scheduled = context.getBeansOfType(Object.class).values().stream()
                .map(AopUtils::getTargetClass)
                .flatMap(type -> Arrays.stream(ReflectionUtils.getAllDeclaredMethods(type)))
                .anyMatch(method -> method.isAnnotationPresent(Scheduled.class)
                        && (method.getName().toLowerCase().contains("flush")
                        || method.getDeclaringClass().getSimpleName().toLowerCase().contains("view")));

        assertThat(scheduled)
                .as("@Scheduled 浏览量 flush 任务未装配：检查 @EnableScheduling 与定时方法")
                .isTrue();
    }

    // ============================================================
    // 辅助
    // ============================================================

    private void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("DELETE FROM tag");
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                CONTENT_ID, 7L, "浏览量测试", 1, "正文", 1, 0, SEED_VIEW_COUNT, 0,
                "2026-10-01 10:00:00");
    }

    private void stubFeign() {
        lenient().when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(briefOf(7L, "阿七"))));
        lenient().when(interactionFeignClient.listLikedContentIds(anyLong(), anyList()))
                .thenReturn(Result.success(List.of()));
    }

    private UserBriefVO briefOf(Long id, String nickname) {
        UserBriefVO vo = new UserBriefVO();
        vo.setId(id);
        vo.setNickname(nickname);
        return vo;
    }

    private void stubRedisHash() {
        pending.clear();
        pending.put(String.valueOf(CONTENT_ID), (long) SEED_VIEW_COUNT);

        hashOps = Mockito.mock(HashOperations.class);
        lenient().when(redisTemplate.opsForHash()).thenReturn(hashOps);

        lenient().when(hashOps.increment(anyString(), any(), anyLong())).thenAnswer(invocation -> {
            Object field = String.valueOf((Object) invocation.getArgument(1));
            long delta = ((Number) invocation.getArgument(2)).longValue();
            return (Long) pending.merge(field, delta,
                    (oldValue, newValue) -> ((Number) oldValue).longValue() + ((Number) newValue).longValue());
        });
        lenient().when(hashOps.get(anyString(), any()))
                .thenAnswer(invocation -> pending.get(String.valueOf((Object) invocation.getArgument(1))));
        lenient().doAnswer(invocation -> {
            pending.put(String.valueOf((Object) invocation.getArgument(1)), toLong(invocation.getArgument(2)));
            return null;
        }).when(hashOps).put(anyString(), any(), any());
        lenient().when(hashOps.putIfAbsent(anyString(), any(), any())).thenAnswer(invocation -> {
            Object field = String.valueOf((Object) invocation.getArgument(1));
            return pending.putIfAbsent(field, toLong(invocation.getArgument(2))) == null;
        });
        lenient().when(hashOps.entries(anyString())).thenAnswer(invocation -> new HashMap<>(pending));
        lenient().when(hashOps.hasKey(anyString(), any()))
                .thenAnswer(invocation -> pending.containsKey(String.valueOf((Object) invocation.getArgument(1))));
        lenient().when(hashOps.delete(anyString(), any())).thenAnswer(invocation -> {
            pending.remove(String.valueOf((Object) invocation.getArgument(1)));
            return 1L;
        });
    }

    private int readViewCount() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/content/contents/" + CONTENT_ID))
                .andExpect(status().isOk())
                .andReturn();
        Number value = JsonPath.read(result.getResponse().getContentAsString(), "$.data.viewCount");
        return value.intValue();
    }

    private int dbViewCount() {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT view_count FROM content WHERE id = ?", Integer.class, CONTENT_ID);
        return value == null ? -1 : value;
    }

    private boolean dbViewCountChangedWithin(long millis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            if (dbViewCount() != SEED_VIEW_COUNT) {
                return true;
            }
            Thread.sleep(25);
        }
        return dbViewCount() != SEED_VIEW_COUNT;
    }

    private void awaitDbViewCount(int expected, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (dbViewCount() == expected) {
                return;
            }
            Thread.sleep(25);
        }
    }

    /** 反射找浏览量计数组件；不引用未来类名，按「类名含 view/counter/count + 有无参 flush」识别 */
    private Object findViewCountBean() {
        return context.getBeansOfType(Object.class).values().stream()
                .filter(bean -> {
                    Class<?> type = AopUtils.getTargetClass(bean);
                    String name = type.getSimpleName().toLowerCase();
                    return (name.contains("view") || name.contains("counter") || name.contains("count"))
                            && findFlushMethod(type) != null;
                })
                .findFirst()
                .orElse(null);
    }

    private Method findFlushMethod(Class<?> type) {
        return Arrays.stream(ReflectionUtils.getAllDeclaredMethods(type))
                .filter(method -> method.getParameterCount() == 0)
                .filter(method -> method.getName().toLowerCase().contains("flush"))
                .findFirst()
                .orElse(null);
    }

    private Method findScheduledFlushMethod(Class<?> type) {
        return Arrays.stream(ReflectionUtils.getAllDeclaredMethods(type))
                .filter(method -> method.isAnnotationPresent(Scheduled.class))
                .filter(method -> method.getParameterCount() == 0)
                .findFirst()
                .orElse(null);
    }

    /** Redis 的 value 可能是 Long 或 String，统一成 Long，避免 merge 时 ClassCastException */
    private long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
    }
}
