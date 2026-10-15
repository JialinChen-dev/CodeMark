package com.codemark.common.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Redis / 缓存基础设施（A4）。
 *
 * <p>
 * 不自定义 StringRedisTemplate bean —— Boot 自动配置已提供，重复定义
 * 会让后续按类型注入的地方二义性启动失败。连接配置在 application.yml 的
 * {@code spring.data.redis.*}：前缀写错会静默回落 localhost（有测试钉住）。
 * </p>
 */
@Configuration
@EnableConfigurationProperties(CacheProperties.class)
public class RedisConfig {

    /**
     * 缓存专用 ObjectMapper（E13：不复用 MVC 的）。必须是静态工厂而不是 @Bean ——
     * 注册成 ObjectMapper bean 会让 Boot 的主 mapper 退位，全部 HTTP 响应换用它序列化，
     * Long→String 口径丢失。
     */
    public static ObjectMapper buildCacheObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        return mapper;
    }
}
