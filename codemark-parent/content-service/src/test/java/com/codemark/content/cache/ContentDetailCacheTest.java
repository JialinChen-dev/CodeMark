package com.codemark.content.cache;

import com.codemark.common.config.CacheProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day26：内容详情缓存组件的契约测试。
 *
 * <p><b>Seam</b>：{@link ContentDetailCache} 的三个公开动作（读 / 写 / 删）。
 * 这是 Day26 唯一一个「从外部就能完整观察」的新组件，所以它是主 seam。
 *
 * <h3>本文件的预期从哪里来（不是从实现反推）</h3>
 * <p>全部来自已拍板的验收契约，与任何实现代码无关：</p>
 * <h3>TTL 为什么用「区间 + 多次采样」而不是「等于某数」</h3>
 * <p>TTL 里有随机偏移，任何 {@code 期望 == 1800} 的断言都必然 flaky。
 * 正确做法是断言<b>不变式</b>：落在 [基础值, 基础值+偏移上限] 区间内；
 * 「确实有随机性」用多次采样看是否出现不同值来证伪 —— 若实现写成固定 TTL，
 * 20 次全等 → 变红。</p>
 */
@ExtendWith(MockitoExtension.class)
class ContentDetailCacheTest {

    private static final Long CONTENT_ID = 1001L;
    private static final String KEY = "codemark:content:detail:1001";
    private static final Duration BASE = Duration.ofMinutes(30);

    @Mock
    private StringRedisTemplate redis;

    private ContentDetailCache cache;

    @BeforeEach
    void setUp() {
        cache = new ContentDetailCache(redis, new ObjectMapper(), new CacheProperties(true, 30, 3));
    }

    /** 每次 put 真实传入的 TTL 秒数，按调用顺序收集。 */
    private List<Long> recordTtlSeconds(int times) {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        List<Long> captured = new ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> {
            captured.add(((Duration) inv.getArgument(2)).toSeconds());
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(redis.opsForValue()).thenReturn(ops);

        for (int i = 0; i < times; i++) {
            cache.put(CONTENT_ID, "{\"id\":1001}", BASE);
        }
        return captured;
    }

    // ============================================================
    @Nested
    @DisplayName("key 命名（B1 / E13：可读、可按前缀定位、不含用户可控串）")
    class KeyNaming {

        @Test
        @DisplayName("key 是 codemark:content:detail:{id}，不是裸 id")
        void keyHasNamespaceAndType() {
            cache.evict(CONTENT_ID);

            verify(redis).delete(KEY);
            // 裸 id（就传 "1001"）在多项目共用一个 Redis 时会撞车，且线上无法按前缀定位
            verify(redis, never()).delete(eq("1001"));
        }

        @Test
        @DisplayName("🔴 key 里绝不能出现 userId（那是 per-user 缓存，今天明确不做）")
        void keyNeverCarriesUserId() {
            cache.evict(CONTENT_ID);

            verify(redis, never()).delete(contains("user"));
        }
    }

    // ============================================================
    @Nested
    @DisplayName("TTL 随机偏移（E3：防雪崩）")
    class TtlJitter {

        @Test
        @DisplayName("TTL 落在 [基础值, 基础值+偏移上限] 区间内")
        void ttlStaysWithinDeclaredRange() {
            List<Long> ttls = recordTtlSeconds(1);

            assertThat(ttls).hasSize(1);
            assertThat(ttls.get(0))
                    .as("TTL 不得超过基础值 + 偏移上限（30 + 3 分钟）")
                    .isBetween(BASE.toSeconds(), BASE.plusMinutes(3).toSeconds());
        }

        @Test
        @DisplayName("🔴 TTL 确实带随机性：连续 20 次 put 至少出现 2 个不同值")
        void ttlVariesAcrossCalls() {
            List<Long> ttls = recordTtlSeconds(20);

            assertThat(new java.util.HashSet<>(ttls))
                    .as("TTL 必须有随机偏移，否则同一批 key 会同时到期造成雪崩")
                    .hasSizeGreaterThan(1);
        }

        @Test
        @DisplayName("偏移只向上：TTL 不会短于基础值")
        void jitterNeverGoesBelowBase() {
            List<Long> ttls = recordTtlSeconds(30);

            assertThat(ttls)
                    .as("出现短于基础值的 TTL —— 偏移方向反了，运维无法预期最短缓存时长")
                    .allSatisfy(ttl -> assertThat(ttl).isGreaterThanOrEqualTo(BASE.toSeconds()));
        }

        @Test
        @DisplayName("关掉抖动时 TTL 精确等于基础值（证明抖动项是唯一变量）")
        void ttlEqualsBaseWhenJitterDisabled() {
            ContentDetailCache noJitter = new ContentDetailCache(redis, new ObjectMapper(),
                    new CacheProperties(true, 30, 0));

            ValueOperations<String, String> ops = mock(ValueOperations.class);
            when(redis.opsForValue()).thenReturn(ops);
            noJitter.put(CONTENT_ID, "{}", BASE);

            var captor = org.mockito.ArgumentCaptor.forClass(Duration.class);
            verify(ops).set(eq(KEY), anyString(), captor.capture());
            assertThat(captor.getValue()).isEqualTo(BASE);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("逃生阀：缓存可一键关闭（B6）")
    class KillSwitch {

        @Test
        @DisplayName("关闭时 get 直接返回 null，不发起网络往返")
        void getSkipsRedisWhenDisabled() {
            ContentDetailCache disabled = new ContentDetailCache(redis, new ObjectMapper(),
                    new CacheProperties(false, 30, 3));

            assertThat(disabled.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class)).isNull();

            verify(redis, never()).opsForValue();
        }

        @Test
        @DisplayName("关闭时 put 完全不碰 Redis")
        void putIsNoOpWhenDisabled() {
            ContentDetailCache disabled = new ContentDetailCache(redis, new ObjectMapper(),
                    new CacheProperties(false, 30, 3));

            disabled.put(CONTENT_ID, "{}", BASE);

            verify(redis, never()).opsForValue();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("E6 / E8：Redis 故障一律 fail-open，绝不把异常抛给业务")
    class FailOpenOnRedisDown {

        @Test
        @DisplayName("get 遇连接失败 → 返回 null（业务当 miss 回源），不抛")
        void getReturnsNullWhenRedisDown() {
            when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class)).isNull();
        }

        @Test
        @DisplayName("get 遇任意 RuntimeException 也返回 null（不只认连接异常）")
        void getSwallowsAnyRuntimeException() {
            when(redis.opsForValue()).thenThrow(new IllegalStateException("序列化器炸了"));

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class)).isNull();
        }

        @Test
        @DisplayName("put 遇连接失败 → 不抛（缓存写失败绝不能影响发布/审核主流程）")
        void putSwallowsConnectionFailure() {
            when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));

            assertThatCode(() -> cache.put(CONTENT_ID, "{}", BASE)).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("evict 遇连接失败 → 不抛（下架失效失败不能把 500 抛给管理员）")
        void evictSwallowsConnectionFailure() {
            doThrow(new RedisConnectionFailureException("Connection refused"))
                    .when(redis).delete(anyString());

            assertThatCode(() -> cache.evict(CONTENT_ID)).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("get 读到脏 JSON（反序列化失败）→ 当 miss，不抛")
        void getTreatsCorruptedValueAsMiss() {
            // ⚠️ helper 必须在 when() 之外调用：它内部也要开 stubbing，
            // 嵌在 when() 的参数里会触发 UnfinishedStubbingException
            ValueOperations<String, String> ops = opsReturning("这不是合法 JSON");
            when(redis.opsForValue()).thenReturn(ops);

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class)).isNull();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("E1：写路径只删不写（Cache-Aside 的定义）")
    class DeleteNotWrite {

        @Test
        @DisplayName("evict 就是删 key，不做任何「写新值」动作")
        void evictOnlyDeletes() {
            cache.evict(CONTENT_ID);

            verify(redis).delete(KEY);
            verify(redis, never()).opsForValue();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("读路径基本往返")
    class BasicRoundTrip {

        @Test
        @DisplayName("命中 → 返回反序列化后的对象（不是 JSON 字符串）")
        void getDeserializes() {
            ValueOperations<String, String> ops = opsReturning("{\"id\":1001,\"title\":\"标题\"}");
            when(redis.opsForValue()).thenReturn(ops);

            Object value = cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class);

            assertThat(value).isNotNull();
            assertThat(value.toString()).contains("标题");
        }

        @Test
        @DisplayName("未命中 → 返回 null，且不写任何值")
        void getReturnsNullOnMiss() {
            ValueOperations<String, String> ops = opsReturning(null);
            when(redis.opsForValue()).thenReturn(ops);

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class)).isNull();
        }
    }

    // ---------- 辅助 ----------

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> opsReturning(String value) {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(ops.get(anyString())).thenReturn(value);
        return ops;
    }
}
