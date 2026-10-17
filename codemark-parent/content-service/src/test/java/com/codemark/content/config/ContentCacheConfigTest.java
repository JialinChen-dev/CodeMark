package com.codemark.content.config;

import com.codemark.common.config.CacheProperties;
import com.codemark.content.cache.ContentCachePayload;
import com.codemark.content.cache.ContentDetailCache;
import com.github.benmanes.caffeine.cache.Cache;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Day27：L1 缓存装配契约（T3 + 拍板#4）——三件套缺一不可，fail-fast 校验配置错误不被逃生阀掩盖。
 */
@ExtendWith(MockitoExtension.class)
class ContentCacheConfigTest {

    private static final String KEY_1 = "codemark:content:detail:1";

    @Mock
    private StringRedisTemplate redis;

    private final ContentCacheConfig config = new ContentCacheConfig();

    private CacheProperties props(int maximumSize, int localTtlSeconds) {
        return new CacheProperties(true, 30, 3, maximumSize, localTtlSeconds);
    }

    @Test
    @DisplayName("L1 bean：命中/未命中计数可读（recordStats 必开，排障靠它）")
    void localCacheStatsAreObservable() {
        Cache<String, ContentCachePayload> l1 = config.contentLocalCacheL1(props(1000, 30));

        l1.put(KEY_1, new ContentCachePayload());
        assertThat(l1.getIfPresent(KEY_1)).isNotNull();
        assertThat(l1.getIfPresent("codemark:content:detail:404")).isNull();

        assertThat(l1.stats().hitCount()).isEqualTo(1);
        assertThat(l1.stats().missCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("contentDetailCache 组装：注入 L1 后读路径走通（T3 装配）")
    void detailCacheWiredWithLocalLayer() {
        Cache<String, ContentCachePayload> l1 = config.contentLocalCacheL1(props(1000, 30));
        ContentDetailCache cache = config.contentDetailCache(redis, props(1000, 30), l1);

        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);

        ContentCachePayload p = new ContentCachePayload();
        p.setTitle("标题A");
        cache.put(1001L, p, Duration.ofMinutes(30));
        clearInvocations(redis);

        ContentCachePayload out = cache.get(1001L, ContentCachePayload.class);

        assertThat(out.getTitle()).isEqualTo("标题A");
        verifyNoInteractions(redis);
    }

    @Test
    @DisplayName("🔴 fail-fast：localTtlSeconds ≥ Redis 基础 TTL → 启动失败（拍板#4：本地必须短于远端）")
    void rejectsLocalTtlNotShorterThanRedis() {
        // Redis 基础 TTL = 30 分钟 = 1800s；本地 1800s 与其相等也拒绝
        CacheProperties bad = props(1000, 1800);

        assertThatThrownBy(() -> config.contentLocalCacheL1(bad))
                .as("本地 TTL 追平远端 = 一致性窗口没有因为本地层而变短，白担一份脏数据风险")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("🔴 fail-fast：localMaximumSize < 1 → 启动失败（拍板#4：无上限 = OOM 红线）")
    void rejectsNonPositiveMaximumSize() {
        assertThatThrownBy(() -> config.contentLocalCacheL1(props(0, 30)))
                .as("maximumSize 是防 OOM 的第一道闸，缺了它 JVM 迟早挂且无 fail-open")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("边界合法：localTtlSeconds = Redis TTL - 1s、maximumSize = 1 都允许（拍板#4）")
    void boundaryValuesAreLegal() {
        assertThatCode(() -> config.contentLocalCacheL1(props(1, 1799)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("🔴 L1 过期按秒装配：localTtlSeconds=30 → 30s，写成 30 分钟则一致性窗口拉满（变异⑤锚点）")
    void localTtlIsConfiguredInSeconds() {
        Cache<String, ContentCachePayload> l1 = config.contentLocalCacheL1(props(1000, 30));

        assertThat(l1.policy().expireAfterWrite().get().getExpiresAfter(java.util.concurrent.TimeUnit.SECONDS))
                .as("localTtlSeconds 单位是秒；误用 ofMinutes 会把一致性窗口从 30s 拉到 30min")
                .isEqualTo(30);
    }

    @Test
    @DisplayName("enabled=false 时校验仍执行（配置错误不能被逃生阀掩盖）")
    void validationRunsEvenWhenDisabled() {
        CacheProperties bad = new CacheProperties(false, 30, 3, 0, 30);

        assertThatThrownBy(() -> config.contentLocalCacheL1(bad))
                .isInstanceOf(IllegalStateException.class);
    }
}
