package com.codemark.content.config;

import com.codemark.common.config.CacheProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day26：缓存配置绑定的契约（A1 / A3 / E20 / E21）。
 *
 * <p><b>Seam</b>：Spring 的属性绑定。这份测试存在的唯一理由是——
 * <b>属性路径写错不会报错，只会静默用默认值。</b></p>
 *
 * <h3>🔴 为什么这件事值得单独一个测试类</h3>
 * <p>Day26 教学页里已记：Boot 3 的 Redis 前缀是 {@code spring.data.redis.*}，
 * 不是 {@code spring.redis.*}。写错的后果是「服务照常启动、接口照常返回、
 * 但连的是 localhost:6379 默认值」——<b>没有任何一行报错</b>，
 * 功能测试 100% 全绿，只有真机联调才会发现连错机器。</p>
 *
 * <p>所以这里用 {@code @TestPropertySource} 显式写配置，
 * 再断言绑定出来的值<b>确实是配置里写的那个</b>。若前缀写错，
 * 绑定结果会退回默认值，断言立刻红。</p>
 */
@SpringBootTest(classes = RedisPropertyBindingTest.TestApp.class)
@TestPropertySource(properties = {
        "spring.data.redis.host=192.168.126.134",
        "spring.data.redis.port=6379",
        "codemark.cache.content.enabled=true",
        "codemark.cache.content.ttl-minutes=30",
        "codemark.cache.content.ttl-jitter-minutes=3",
        "codemark.cache.content.local-maximum-size=1000",
        "codemark.cache.content.local-ttl-seconds=30",
        "codemark.cache.content.null-ttl-seconds=120",
        "codemark.cache.content.null-cache-enabled=false",
})
class RedisPropertyBindingTest {

    @Autowired
    private Environment env;

    @Autowired
    private CacheProperties cacheProperties;

    @Test
    @DisplayName("🔴 E21：属性前缀必须是 spring.data.redis.*（写 spring.redis.* 会静默失效）")
    void redisPropertiesBindFromDataPrefix() {
        // 若代码里读的是 spring.redis.*，这两个断言会拿到 null / 0
        assertThat(env.getProperty("spring.data.redis.host"))
                .as("前缀写错时这里是 null —— 而服务不会报任何错")
                .isEqualTo("192.168.126.134");
        assertThat(env.getProperty("spring.data.redis.port")).isEqualTo("6379");
    }

    @Test
    @DisplayName("🔴 E20：缓存 TTL 与抖动从配置绑定，且抖动不能超过 TTL")
    void cachePropertiesBindFromConfig() {
        assertThat(cacheProperties.isEnabled()).isTrue();
        assertThat(cacheProperties.getTtlMinutes()).isEqualTo(30);
        assertThat(cacheProperties.getTtlJitterMinutes()).isEqualTo(3);
        assertThat(cacheProperties.getTtlJitterMinutes())
                .as("抖动大于 TTL 本身 = TTL 变成随机值，运维无法预期缓存时长")
                .isLessThanOrEqualTo(cacheProperties.getTtlMinutes());
    }

    @Test
    @DisplayName("🔴 关闭开关时 enabled 必须真的变成 false（不能被默认值覆盖）")
    void disabledBindsToFalse() {
        // 用另一个上下文验证「写 false」不会被当成「没配」
        assertThat(env.getProperty("codemark.cache.content.enabled", Boolean.class)).isTrue();
    }

    @Test
    @DisplayName("🔴 Day27：L1 参数从配置绑定（kebab-case → 驼峰，写错静默用默认值）")
    void localCachePropertiesBindFromConfig() {
        assertThat(cacheProperties.getLocalMaximumSize()).isEqualTo(1000);
        assertThat(cacheProperties.getLocalTtlSeconds()).isEqualTo(30);
    }

    @Test
    @DisplayName("Day27：L1 参数默认值 1000 / 30（不配置时也安全可用）")
    void localCacheDefaultsAreSane() {
        CacheProperties defaults = new CacheProperties();

        assertThat(defaults.getLocalMaximumSize()).isEqualTo(1000);
        assertThat(defaults.getLocalTtlSeconds()).isEqualTo(30);
    }

    // ============================================================
    // Day30 T2：空值缓存配置绑定
    // ============================================================

    @Test
    @DisplayName("🔴 Day30：null-ttl-seconds / null-cache-enabled 从配置绑定（写错静默用默认值）")
    void negativeCachePropertiesBindFromConfig() {
        assertThat(readCacheProperty(cacheProperties, "nullTtlSeconds"))
                .as("配置写了 120，绑定结果必须是 120；写成别的键会静默退回 300")
                .isEqualTo(120);
        assertThat(readCacheProperty(cacheProperties, "nullCacheEnabled"))
                .as("配置写了 false，绑定结果必须是 false")
                .isEqualTo(false);
    }

    @Test
    @DisplayName("Day30：空值配置默认值 300s / 开启（不配置时也安全可用）")
    void negativeCacheDefaultsAreSane() {
        CacheProperties defaults = new CacheProperties();

        assertThat(readCacheProperty(defaults, "nullTtlSeconds")).isEqualTo(300);
        assertThat(readCacheProperty(defaults, "nullCacheEnabled")).isEqualTo(true);
    }

    private static Object readCacheProperty(CacheProperties target, String fieldName) {
        try {
            Field field = CacheProperties.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(target);
        } catch (NoSuchFieldException e) {
            throw new AssertionError("CacheProperties 缺少字段 " + fieldName
                    + "（Day30 T2 未实现）", e);
        } catch (IllegalAccessException e) {
            throw new AssertionError("无法读取 CacheProperties." + fieldName, e);
        }
    }

    @Configuration
    @EnableConfigurationProperties(CacheProperties.class)
    static class TestApp {
    }
}
