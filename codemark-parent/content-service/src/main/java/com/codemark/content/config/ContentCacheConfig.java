package com.codemark.content.config;

import com.codemark.common.config.CacheProperties;
import com.codemark.common.config.RedisConfig;
import com.codemark.content.cache.ContentCachePayload;
import com.codemark.content.cache.ContentDetailCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 内容缓存装配。
 *
 * 第二参是缓存专用 ObjectMapper（E13），
 * 只能在这里手动组装 —— 注册成 ObjectMapper bean 会让 Boot 主 mapper 退位
 * （见 RedisConfig#buildCacheObjectMapper）。
 */
@Configuration
public class ContentCacheConfig {

    /** L1 本地缓存（Day27）：泛型锁死 Payload 防 VO 进缓存，recordStats 让「配了没生效」可观测 */
    @Bean
    public Cache<String, ContentCachePayload> contentLocalCacheL1(CacheProperties properties) {
        // fail-fast（拍板#4）：本地 TTL 必须短于 Redis 基础 TTL，否则一致性窗口没有因 L1 而变短
        long redisBaseSeconds = Duration.ofMinutes(properties.getTtlMinutes()).toSeconds();
        if (properties.getLocalTtlSeconds() >= redisBaseSeconds) {
            throw new IllegalStateException("codemark.cache.content.local-ttl-seconds("
                    + properties.getLocalTtlSeconds() + ") 必须小于 Redis 基础 TTL "
                    + redisBaseSeconds + "s —— 本地 TTL 就是跨实例一致性窗口");
        }
        // maximumSize 是防 OOM 唯一闸，无上限缓存没有 fail-open 可言
        if (properties.getLocalMaximumSize() < 1) {
            throw new IllegalStateException("codemark.cache.content.local-maximum-size("
                    + properties.getLocalMaximumSize() + ") 必须 ≥ 1");
        }
        return Caffeine.newBuilder()
                .maximumSize(properties.getLocalMaximumSize())
                // expireAfterWrite 而非 expireAfterAccess：过期按写入算，热 key 不能续命（B7）
                .expireAfterWrite(Duration.ofSeconds(properties.getLocalTtlSeconds()))
                .recordStats()
                .build();
    }

    @Bean
    public ContentDetailCache contentDetailCache(StringRedisTemplate redisTemplate,
            CacheProperties properties,
            Cache<String, ContentCachePayload> localCache) {
        return new ContentDetailCache(redisTemplate, RedisConfig.buildCacheObjectMapper(),
                properties, localCache);
    }
}
