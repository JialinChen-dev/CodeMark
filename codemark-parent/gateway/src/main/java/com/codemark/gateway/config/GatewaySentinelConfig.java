package com.codemark.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.codemark.gateway.filter.FilterOrders;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 网关 Sentinel 过滤器装配（Day34 T3）。
 *
 * <p>SCA 自动装配会注册一个 {@link SentinelGatewayFilter}，order 默认
 * {@code Integer.MIN_VALUE}（跑在鉴权 -100 前面，未登录请求会先被限成 429）。
 * 它的 Bean 方法带 {@code @ConditionalOnMissingBean}，所以这里注册自定义 Bean 即可覆盖，
 * 不需要也不应该再手工排除自动装配。</p>
 *
 * <p>⚠️ 覆盖之后，{@code spring.cloud.sentinel.scg.order} 这个配置项就不再生效
 * （SCA 的 Bean 不会创建，读取它的代码也不会执行）；order 的唯一真源是
 * {@link FilterOrders#RATE_LIMIT}。不要在 yml 里再写一个 order 形成两套口径。</p>
 */
@Configuration
public class GatewaySentinelConfig {

    @Bean
    public SentinelGatewayFilter sentinelGatewayFilter() {
        return new SentinelGatewayFilter(FilterOrders.RATE_LIMIT);
    }
}
