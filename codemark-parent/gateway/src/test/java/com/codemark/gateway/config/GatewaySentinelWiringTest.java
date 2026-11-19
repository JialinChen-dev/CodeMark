package com.codemark.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.codemark.gateway.filter.AuthGlobalFilter;
import com.codemark.gateway.filter.FilterOrders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.ApplicationContext;
import org.springframework.core.Ordered;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sentinel 过滤器<b>装配与顺序</b>测试（Day34 T3 的验收点）。
 *
 * <p>这里断言的是容器事实，不是某个类的内部实现：</p>
 * <ol>
 * <li><b>只能有一个</b> {@link SentinelGatewayFilter}。SCA 自动装配会注册一个（order 默认
 * {@code Integer.MIN_VALUE}），我们再注册一个自定义 Bean。依赖 {@code @ConditionalOnMissingBean}
 * 让自动装配让位；一旦两个都在，每个请求会被计两次 entry，<b>实际阈值直接减半</b>，
 * 而且完全静默。</li>
 * <li><b>order 必须是 -90</b>：晚于鉴权 {@code AUTH=-100}，早于路由转发 {@code Integer.MAX_VALUE}。
 * 顺序错了的症状是「401 变成 429」或「请求已经发往下游才限流」。</li>
 * </ol>
 *
 * <p><b>关于通用 WebFlux 过滤器</b>：{@code spring-cloud-alibaba-sentinel-gateway} 自带
 * {@code GatewayEnvironmentPostProcessor}，会把 {@code spring.cloud.sentinel.filter.enabled}
 * 的默认值设成 {@code false}（不是靠 yml 手动关的）。同时 MOCK 环境的
 * WebApplicationType 不是 REACTIVE，本来就看不见这个 Bean。
 * 因此「属性为 false 且没有 SentinelWebFluxFilter」放在
 * {@code GatewayRateLimitE2ETest} 里断言；放在这里会得到一个恒绿的假保护。</p>
 *
 * <p>红灯原因（T3 未落地时）：自动装配的 Filter order 是 {@code Integer.MIN_VALUE}。</p>
 */
@SpringBootTest
class GatewaySentinelWiringTest {

    @Autowired
    private ApplicationContext ctx;

    @Test
    @DisplayName("容器里恰好一个 SentinelGatewayFilter（自定义 Bean 覆盖自动装配，不能双计数）")
    void exactlyOneGatewaySentinelFilter() {
        Map<String, SentinelGatewayFilter> filters = ctx.getBeansOfType(SentinelGatewayFilter.class);

        assertThat(filters)
                .as("两个 Filter 会让同一请求计两次 entry，阈值实际减半；"
                        + "应依赖自动装配的 @ConditionalOnMissingBean 让自定义 Bean 生效")
                .hasSize(1);
    }

    @Test
    @DisplayName("限流 order = -90：晚于鉴权 -100，早于路由转发 Integer.MAX_VALUE")
    void rateLimitSitsBetweenAuthAndRouting() {
        int rateLimitOrder = FilterOrders.RATE_LIMIT;

        assertThat(rateLimitOrder)
                .as("FilterOrders.RATE_LIMIT 必须固定为 -90（Day34 已拍板）")
                .isEqualTo(-90);
        assertThat(rateLimitOrder)
                .as("限流必须晚于鉴权：否则未登录请求会先被限成 429，而契约要求 401")
                .isGreaterThan(FilterOrders.AUTH);
        assertThat(rateLimitOrder)
                .as("限流必须早于 NettyRoutingFilter（最低优先级），否则请求已经发往下游才判定")
                .isLessThan(Integer.MAX_VALUE);

        assertThat(onlyGatewayFilter().getOrder())
                .as("Filter 必须使用 FilterOrders.RATE_LIMIT；SCA 默认是 Integer.MIN_VALUE，会跑到鉴权前面")
                .isEqualTo(rateLimitOrder);
    }

    @Test
    @DisplayName("鉴权过滤器必须先于限流过滤器执行（未登录发布不能变成 429）")
    void authFilterRunsBeforeRateLimit() {
        List<GlobalFilter> filters = ctx.getBeansOfType(GlobalFilter.class).values().stream()
                .sorted(Comparator.comparingInt(GatewaySentinelWiringTest::orderOf))
                .toList();

        int authIndex = indexOf(filters, AuthGlobalFilter.class);
        int rateLimitIndex = indexOf(filters, SentinelGatewayFilter.class);

        assertThat(authIndex).as("AuthGlobalFilter 必须注册").isGreaterThanOrEqualTo(0);
        assertThat(rateLimitIndex).as("SentinelGatewayFilter 必须注册").isGreaterThanOrEqualTo(0);
        assertThat(authIndex)
                .as("按 order 排序后鉴权必须排在限流之前：AUTH=-100 < RATE_LIMIT=-90")
                .isLessThan(rateLimitIndex);
    }

    // ==================== 辅助 ====================

    private SentinelGatewayFilter onlyGatewayFilter() {
        Map<String, SentinelGatewayFilter> filters = ctx.getBeansOfType(SentinelGatewayFilter.class);
        assertThat(filters).as("容器里必须恰好一个 SentinelGatewayFilter").hasSize(1);
        return filters.values().iterator().next();
    }

    private static int orderOf(GlobalFilter filter) {
        return filter instanceof Ordered ordered ? ordered.getOrder() : Ordered.LOWEST_PRECEDENCE;
    }

    private static int indexOf(List<GlobalFilter> filters, Class<?> type) {
        for (int i = 0; i < filters.size(); i++) {
            if (type.isInstance(filters.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
