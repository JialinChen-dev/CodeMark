package com.codemark.content.config;

import com.codemark.common.config.CacheProperties;
import com.codemark.common.config.RedisConfig;
import com.codemark.content.cache.ContentDetailCache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;

/**
 * 内容缓存装配（Day26）。
 *
 * <p>
 * ContentDetailCache 不用 @Component：第二参是缓存专用 ObjectMapper（E13），
 * 只能在这里手动组装 —— 注册成 ObjectMapper bean 会让 Boot 主 mapper 退位
 * （见 RedisConfig#buildCacheObjectMapper）。
 * </p>
 */
@Slf4j
@Configuration
public class ContentCacheConfig {

    @Bean
    public ContentDetailCache contentDetailCache(StringRedisTemplate redisTemplate,
            CacheProperties properties) {
        return new ContentDetailCache(redisTemplate, RedisConfig.buildCacheObjectMapper(), properties);
    }

    /**
     * A9③ 守卫：失效挂接在「review 是事务方法」上，注解编译器不查，
     * 被误删时启动即 ERROR，绝不静默。
     */
    @Bean
    public SmartInitializingSingleton reviewTransactionalGuard() {
        return () -> {
            try {
                Method review = Class.forName("com.codemark.content.service.ContentReviewServiceImpl")
                        .getMethod("review", Long.class, Byte.class, String.class, Long.class);
                if (review.getAnnotation(Transactional.class) == null) {
                    log.error("ContentReviewServiceImpl.review 丢失 @Transactional —— "
                            + "状态变更与审计行的同生共死被破坏，请立即恢复");
                }
            } catch (ReflectiveOperationException e) {
                log.error("未找到 ContentReviewServiceImpl.review(Long, Byte, String, Long) —— "
                        + "签名变了，缓存失效挂接点需要复核", e);
            }
        };
    }
}
