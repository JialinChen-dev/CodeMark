package com.codemark.content.cache;

import com.codemark.common.config.CacheProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 内容详情缓存组件的契约测试（Day26 + Day27），Seam = 读 / 写 / 删三动作。
 * 预期全部来自已拍板契约（B1-B8 / E / P），与实现无关。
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
        cache = new ContentDetailCache(redis, new ObjectMapper(),
                props(true, 30, 3, 1000, 30), defaultLocalCache());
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
    // TTL 有随机偏移，断言「等于某数」必然 flaky：改为断言区间不变式 + 多次采样看随机性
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
                    props(true, 30, 0, 1000, 30), defaultLocalCache());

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
                    props(false, 30, 3, 1000, 30), defaultLocalCache());

            assertThat(disabled.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class).isMiss()).isTrue();

            verify(redis, never()).opsForValue();
        }

        @Test
        @DisplayName("关闭时 put 完全不碰 Redis")
        void putIsNoOpWhenDisabled() {
            ContentDetailCache disabled = new ContentDetailCache(redis, new ObjectMapper(),
                    props(false, 30, 3, 1000, 30), defaultLocalCache());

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

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class).isMiss()).isTrue();
        }

        @Test
        @DisplayName("get 遇任意 RuntimeException 也返回 null（不只认连接异常）")
        void getSwallowsAnyRuntimeException() {
            when(redis.opsForValue()).thenThrow(new IllegalStateException("序列化器炸了"));

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class).isMiss()).isTrue();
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

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class).isMiss()).isTrue();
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

            ContentCachePayload value = cache.get(CONTENT_ID, ContentCachePayload.class).value();

            assertThat(value).isNotNull();
            assertThat(value.getTitle()).isEqualTo("标题");
        }

        @Test
        @DisplayName("未命中 → 返回 null，且不写任何值")
        void getReturnsNullOnMiss() {
            ValueOperations<String, String> ops = opsReturning(null);
            when(redis.opsForValue()).thenReturn(ops);

            assertThat(cache.get(CONTENT_ID, com.codemark.content.cache.ContentCachePayload.class).isMiss()).isTrue();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · L1 命中路径（B1：0 网络 0 SQL，连 Redis 都不碰）")
    class L1HitPath {

        @Test
        @DisplayName("L1 命中 → 返回 put 时的值，且全程 0 Redis 交互（B1）")
        void hitServedWithoutRedis() {
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            cache.put(CONTENT_ID, payload("标题A"), BASE);
            clearInvocations(redis);

            ContentCachePayload out = cache.get(CONTENT_ID, ContentCachePayload.class).value();

            assertThat(out).isNotNull();
            assertThat(out.getTitle()).isEqualTo("标题A");
            verifyNoInteractions(redis);
        }

        @Test
        @DisplayName("🔴 读时拷贝：修改 get 返回的对象，下一次读不受影响（B4 / 变异①锚点）")
        void readReturnsCopy() {
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            cache.put(CONTENT_ID, payload("标题A"), BASE);

            cache.get(CONTENT_ID, ContentCachePayload.class).value().setTitle("污染");

            assertThat(cache.get(CONTENT_ID, ContentCachePayload.class).value().getTitle())
                    .as("返回缓存内同一个引用 = 调用方一次 set 就污染缓存，浏览量会自己涨且无报错")
                    .isEqualTo("标题A");
        }

        @Test
        @DisplayName("🔴 存时拷贝：put 之后修改原对象，缓存值不变（B4 / 变异②锚点）")
        void storeCopiesInput() {
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            ContentCachePayload input = payload("标题A");
            cache.put(CONTENT_ID, input, BASE);
            input.setTitle("污染");

            assertThat(cache.get(CONTENT_ID, ContentCachePayload.class).value().getTitle())
                    .as("把调用方仍持有的引用存进缓存 = 后续修改泄漏进缓存")
                    .isEqualTo("标题A");
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · 两级回填（B3：L2 命中与 DB 回源都要回填 L1）")
    class TwoLevelBackfill {

        @Test
        @DisplayName("L2 命中后回填 L1：第二次读不再查 Redis（B3）")
        void l2HitBackfillsL1() {
            ValueOperations<String, String> ops = opsReturning("{\"id\":1001,\"title\":\"来自L2\"}");
            when(redis.opsForValue()).thenReturn(ops);

            ContentCachePayload first = cache.get(CONTENT_ID, ContentCachePayload.class).value();
            ContentCachePayload second = cache.get(CONTENT_ID, ContentCachePayload.class).value();

            assertThat(first.getTitle()).isEqualTo("来自L2");
            assertThat(second.getTitle()).isEqualTo("来自L2");
            verify(ops, times(1)).get(anyString());
        }

        @Test
        @DisplayName("🔴 L2 miss 的 null 不进 L1：之后 L2 有值时仍会去查（教学页决策② / 雷3）")
        void nullMissNeverCachedLocally() {
            ValueOperations<String, String> ops = opsReturning(null);
            when(redis.opsForValue()).thenReturn(ops);
            assertThat(cache.get(CONTENT_ID, ContentCachePayload.class).isMiss()).isTrue();

            when(ops.get(anyString())).thenReturn("{\"id\":1001,\"title\":\"后来有了\"}");
            ContentCachePayload second = cache.get(CONTENT_ID, ContentCachePayload.class).value();

            assertThat(second.getTitle()).isEqualTo("后来有了");
            verify(ops, times(2)).get(anyString());
        }

        @Test
        @DisplayName("🔴 Redis 写失败 → put 不抛，且值仍进 L1（B3 先 L2 后 L1 + E6 fail-open）")
        void putBackfillsLocalEvenWhenRedisDown() {
            when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("Connection refused"));

            assertThatCode(() -> cache.put(CONTENT_ID, payload("标题A"), BASE)).doesNotThrowAnyException();

            // get 若落到 L2 会撞上同样的异常被吞成 null；非 null 即证明来自 L1
            ContentCachePayload out = cache.get(CONTENT_ID, ContentCachePayload.class).value();
            assertThat(out).isNotNull();
            assertThat(out.getTitle()).isEqualTo("标题A");
            verify(redis, times(1)).opsForValue();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · 失效两层（B5：evict 必须删两层，key 同名是前提）")
    class EvictBothLayers {

        @Test
        @DisplayName("🔴 evict 后读不到旧值：L1 已失效，拿到的是 L2 的新值（B5 / 变异③锚点）")
        void evictInvalidatesLocalLayer() {
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            cache.put(CONTENT_ID, payload("旧标题"), BASE);

            ValueOperations<String, String> ops = opsReturning("{\"id\":1001,\"title\":\"下架后状态\"}");
            when(redis.opsForValue()).thenReturn(ops);
            cache.evict(CONTENT_ID);

            assertThat(cache.get(CONTENT_ID, ContentCachePayload.class).value().getTitle())
                    .as("L1 没被删的话，这里会返回 put 时的「旧标题」且不查 Redis")
                    .isEqualTo("下架后状态");
            verify(ops, times(1)).get(anyString());
        }

        @Test
        @DisplayName("evict 返回值语义不变：Redis 删成功 → true（P7）")
        void evictReturnsTrueOnSuccess() {
            assertThat(cache.evict(CONTENT_ID)).isTrue();
        }

        @Test
        @DisplayName("evict 返回值语义不变：Redis 删失败 → false 且不抛（P7 / E6）")
        void evictReturnsFalseOnRedisFailure() {
            doThrow(new RedisConnectionFailureException("Connection refused"))
                    .when(redis).delete(anyString());

            assertThat(cache.evict(CONTENT_ID)).isFalse();
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · 逃生阀覆盖 L1（B6：关闭后行为与无缓存完全一致）")
    class KillSwitchCoversLocalLayer {

        @Test
        @DisplayName("🔴 运行时关闭开关：L1 里已有的数据也不许泄露（B6）")
        void disabledSkipsLocalLayerToo() {
            CacheProperties ownProps = props(true, 30, 3, 1000, 30);
            ContentDetailCache own = new ContentDetailCache(redis, new ObjectMapper(),
                    ownProps, defaultLocalCache());
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            own.put(CONTENT_ID, payload("标题A"), BASE);

            ownProps.setEnabled(false);
            clearInvocations(redis);

            assertThat(own.get(CONTENT_ID, ContentCachePayload.class).isMiss())
                    .as("关掉开关后 L1 若还供数，就不是「与无缓存完全一致」")
                    .isTrue();
            verifyNoInteractions(redis);
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · 本地 TTL（B7：30 秒 expireAfterWrite；决策⑥禁 expireAfterAccess）")
    class LocalTtl {

        @Test
        @DisplayName("写入 29 秒后仍命中 L1（B7）")
        void withinTtlHitsLocal() {
            FakeTicker ticker = new FakeTicker();
            ContentDetailCache timed = cacheWithTicker(ticker);
            when(redis.opsForValue()).thenReturn(mock(ValueOperations.class));
            timed.put(CONTENT_ID, payload("标题A"), BASE);

            ticker.advanceSeconds(29);
            clearInvocations(redis);

            assertThat(timed.get(CONTENT_ID, ContentCachePayload.class).value().getTitle()).isEqualTo("标题A");
            verifyNoInteractions(redis);
        }

        @Test
        @DisplayName("写入 31 秒后 L1 过期回落 L2：值来自 Redis（B7 两级互补）")
        void afterTtlFallsBackToL2() {
            FakeTicker ticker = new FakeTicker();
            ContentDetailCache timed = cacheWithTicker(ticker);
            ValueOperations<String, String> ops = opsReturning("{\"id\":1001,\"title\":\"L2接住\"}");
            when(redis.opsForValue()).thenReturn(ops);
            timed.put(CONTENT_ID, payload("标题A"), BASE);

            ticker.advanceSeconds(31);
            ContentCachePayload out = timed.get(CONTENT_ID, ContentCachePayload.class).value();

            assertThat(out.getTitle())
                    .as("本地 TTL 短于 Redis TTL：L1 过期后由 L2 接住，而不是打 DB")
                    .isEqualTo("L2接住");
            verify(ops, times(1)).get(anyString());
        }

        @Test
        @DisplayName("🔴 过期按写入时间算，不按访问时间算（决策⑥：expireAfterAccess 陷阱题）")
        void expiryCountsFromWriteNotAccess() {
            FakeTicker ticker = new FakeTicker();
            ContentDetailCache timed = cacheWithTicker(ticker);
            ValueOperations<String, String> ops = opsReturning("{\"id\":1001,\"title\":\"L2接住\"}");
            when(redis.opsForValue()).thenReturn(ops);
            timed.put(CONTENT_ID, payload("标题A"), BASE);

            ticker.advanceSeconds(20);
            assertThat(timed.get(CONTENT_ID, ContentCachePayload.class).value().getTitle()).isEqualTo("标题A");

            ticker.advanceSeconds(25);
            assertThat(timed.get(CONTENT_ID, ContentCachePayload.class).value().getTitle())
                    .as("若误用 expireAfterAccess，这次读会续命命中「标题A」——热 key 永不过期，一致性窗口无限")
                    .isEqualTo("L2接住");
        }
    }

    // ============================================================
    @Nested
    @DisplayName("Day27 · 容量上限（B8：maximumSize 超限必淘汰）")
    class MaximumSizeEviction {

        @Test
        @DisplayName("超出容量后硬上限生效：只留 maximumSize 条，缺席者回落 L2（B8/E9）")
        void evictsBeyondCapacity() {
            Cache<String, ContentCachePayload> small = Caffeine.newBuilder()
                    .maximumSize(2)
                    .executor(Runnable::run)
                    .recordStats()
                    .build();
            ContentDetailCache smallCache = new ContentDetailCache(redis, new ObjectMapper(),
                    props(true, 30, 3, 2, 30), small);
            ValueOperations<String, String> ops = opsReturning("{\"id\":1,\"title\":\"L2接住\"}");
            when(redis.opsForValue()).thenReturn(ops);

            smallCache.put(1L, payload("一"), BASE);
            smallCache.put(2L, payload("二"), BASE);
            smallCache.put(3L, payload("三"), BASE);

            // 谁被逐出、回填再准入挤掉谁，都由 W-TinyLFU 按频率决定（需求 B8 原文），不承诺次序——
            // 能钉死的是防 OOM 硬上限与两级互补
            assertThat(small.estimatedSize())
                    .as("超过 maximumSize 必须立即收敛到上限（防 OOM 唯一闸，E9）")
                    .isEqualTo(2);

            // 3 个 key 只有 2 个坑：至少一条缺席，但每次读都必须有值（L1 或 L2 接住，两级无空洞）
            assertThat(smallCache.get(1L, ContentCachePayload.class).isHit()).isTrue();
            assertThat(smallCache.get(2L, ContentCachePayload.class).isHit()).isTrue();
            assertThat(smallCache.get(3L, ContentCachePayload.class).isHit()).isTrue();

            assertThat(small.stats().missCount())
                    .as("容量超限必然产生本地未命中，且 recordStats 可观测（B8）")
                    .isGreaterThanOrEqualTo(1);
            assertThat(small.stats().hitCount() + small.stats().missCount())
                    .as("3 次读全部计入统计")
                    .isEqualTo(3);
            assertThat(small.estimatedSize())
                    .as("回填后仍不破上限")
                    .isEqualTo(2);
        }
    }

    // ---------- 辅助 ----------

    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> opsReturning(String value) {
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(ops.get(anyString())).thenReturn(value);
        return ops;
    }

    // ---------- Day27 辅助 ----------

    /** 既有用例的构造器适配：与生产装配同参的默认本地缓存 */
    private static Cache<String, ContentCachePayload> defaultLocalCache() {
        return Caffeine.newBuilder()
                .maximumSize(1000)
                .expireAfterWrite(Duration.ofSeconds(30))
                .recordStats()
                .build();
    }

    /** 用假时钟构建的实例：TTL 过期验证不靠 sleep */
    private ContentDetailCache cacheWithTicker(FakeTicker ticker) {
        Cache<String, ContentCachePayload> l1 = Caffeine.newBuilder()
                .maximumSize(1000)
                .expireAfterWrite(Duration.ofSeconds(30))
                .ticker(ticker)
                .executor(Runnable::run)
                .build();
        return new ContentDetailCache(redis, new ObjectMapper(),
                props(true, 30, 3, 1000, 30), l1);
    }

    /** 无参构造 + setter：Day30 给 CacheProperties 增字段后不绑死构造器签名 */
    private static CacheProperties props(boolean enabled, int ttlMinutes, int jitterMinutes,
            int maximumSize, int localTtlSeconds) {
        CacheProperties p = new CacheProperties();
        p.setEnabled(enabled);
        p.setTtlMinutes(ttlMinutes);
        p.setTtlJitterMinutes(jitterMinutes);
        p.setLocalMaximumSize(maximumSize);
        p.setLocalTtlSeconds(localTtlSeconds);
        return p;
    }

    private ContentCachePayload payload(String title) {
        ContentCachePayload p = new ContentCachePayload();
        p.setId(CONTENT_ID);
        p.setTitle(title);
        p.setStatus(1);
        return p;
    }
}
