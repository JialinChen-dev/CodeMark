package com.codemark.interaction.config;

import com.codemark.interaction.service.impl.DanmakuCounter;
import com.codemark.interaction.service.impl.DanmakuRateLimiter;
import com.codemark.interaction.service.impl.RedissonDanmakuCounter;
import org.redisson.api.RedissonClient;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 互动服务的组件装配。
 *
 * <p>只放<b>需要构造参数的</b> bean。无参的（{@code JwtUtils} 那种）
 * 留在各自的位置，不为了「配置集中」而集中 ——
 * 一次跳转只为读一个构造参数，是让人多点一次的成本换零收益。</p>
 */
@Configuration
public class InteractionConfig {

    /** 限流计数的 Redis 实现（契约 3.7）。唯一装配点：换实现只改这一处。 */
    @Bean
    public DanmakuCounter danmakuCounter(RedissonClient redissonClient) {
        return new RedissonDanmakuCounter(redissonClient);
    }

    /**
     * Redisson 默认失败要重试 3 次、间隔 1.5s —— 实测 Redis 不可用时每次发弹幕要挂约 5 秒才降级，
     * 与"后端抖一下就该快速降级、不能让线程挂着等"（Day28 E3）相反。
     * 压到重试 1 次 / 间隔 200ms：降级在毫秒级完成，失败仍抛 RedisException 走降级分支。
     */
    @Bean
    public RedissonAutoConfigurationCustomizer redissonFastFail() {
        // timeout 也显式给：spring.data.redis.timeout 管的是 Spring 那个客户端，
        // Redisson 自建连接池有自己的一份配置（两套客户端，配置不共享）。
        return config -> config.useSingleServer()
                .setTimeout(500)
                .setRetryAttempts(1)
                .setRetryInterval(200);
    }

    /**
     * 弹幕频控器（契约 3.7 的 3006）。
     *
     * <p>Day28 兑现了原注释的预告：计数从本进程 map 换成 Redis 共享计数（装配只改这一处），
     * 多实例部署下才真的是"窗口内最多 3 条"，而不是"每实例 3 条"。</p>
     */
    @Bean
    public DanmakuRateLimiter danmakuRateLimiter(DanmakuCounter danmakuCounter) {
        return new DanmakuRateLimiter(danmakuCounter);
    }
}