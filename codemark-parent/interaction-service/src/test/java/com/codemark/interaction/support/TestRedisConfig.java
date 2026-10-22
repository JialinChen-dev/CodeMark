package com.codemark.interaction.support;

import com.codemark.interaction.service.impl.DanmakuCounter;
import org.mockito.Mockito;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/** 测试环境替身：让"无 Redis 时全上下文测试也必须绿"（Day28 R1）成立，不连任何真实例。 */
@Configuration
public class TestRedisConfig {

    /** 让 Redisson 自动配置让位（client bean 带 ConditionalOnMissingBean），替身不连任何东西 */
    @Bean
    public RedissonClient redissonClient() {
        return Mockito.mock(RedissonClient.class);
    }

    /**
     * 限流计数换成内存替身：上下文测试走与生产同一套语义，但不依赖 Redis。
     * 方法名与生产的 {@code danmakuCounter} 不同名 —— 默认 {@code allow-bean-definition-overriding=false}，
     * 同名会直接 BeanDefinitionOverrideException（起不来），@Primary 只用于选中。
     */
    @Bean
    @Primary
    public DanmakuCounter testDanmakuCounter() {
        return new FakeDanmakuCounter();
    }
}
