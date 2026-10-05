package com.codemark.interaction.config;

import com.codemark.interaction.service.impl.DanmakuRateLimiter;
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

    /**
     * 弹幕频控器（契约 3.7 的 3006）。
     *
     * <p>不是 {@code @Component}：它有可调的窗口与阈值，
     * 将来要挪到 Redis 实现时，换的只是这个工厂方法而不是散落各处的 new。</p>
     */
    @Bean
    public DanmakuRateLimiter danmakuRateLimiter() {
        return new DanmakuRateLimiter();
    }
}