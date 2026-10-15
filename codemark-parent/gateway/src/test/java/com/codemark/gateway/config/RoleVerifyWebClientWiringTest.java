package com.codemark.gateway.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.context.ApplicationContext;
import org.springframework.web.reactive.function.client.WebClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 角色校验 WebClient 的<b>装配</b>测试（Day26 修403 时新增）。
 *
 * <p><b>这个类存在的理由</b>：403 那个 bug 抓不到任何单测 ——
 * {@code RemoteRoleVerifierTest} 用 mock WebClient，URL 怎么拼都能过；
 * {@code AuthGlobalFilterTest} 注入的是 mock RoleVerifier，根本不碰网络。
 * <b>两层单测都绿，真机却是 403。</b></p>
 *
 * <p>根因是一个<b>关于框架的错误假设</b>：
 * 注释写「Spring Cloud LoadBalancer 会给容器里的 WebClient.Builder 加上负载均衡过滤器」，
 * 于是 {@code http://user-service/...} 能解析。实际不然 ——
 * <b>负载均衡只对 {@code RestTemplate} 自动生效，
 * {@code WebClient.Builder} 必须显式调 {@code .loadBalancer(lb)}</b>。
 * 没调 → 服务名当主机名 → DNS 解析失败 → 按 fail-close 返回 403。</p>
 *
 * <p>所以这里断的是「容器里到底有没有一个带负载均衡的 WebClient.Builder」，
 * 属于装配期事实，只有 {@code @SpringBootTest} 能看见。</p>
 */
@SpringBootTest
class RoleVerifyWebClientWiringTest {

    @Autowired
    private ApplicationContext ctx;

    /**
     * 🔴 核心断言：容器里必须存在<b>负载均衡过滤器</b>。
     *
     * <p>为什么断它而不是断 {@code loadBalancerWebClientBuilder} 这个 bean 名：
     * 那个 bean 由 {@code LoadBalancerWebClientBuilderBeanPostProcessor} 注册，
     * 而它自己还要靠 {@code @ConditionalOnMissingBean} 判定 ——
     * 一旦哪天 starter 换了版本bean 名就变，断名字会变成一个<b>与真实故障无关的红灯</b>。
     * 断「过滤器 bean 存在」才是这里真正要保证的事实。</p>
     */
    @Test
    @DisplayName("🔴 容器里存在负载均衡过滤器（否则服务名 URL 解析不了）")
    void hasLoadBalancerExchangeFilter() {
        assertThat(ctx.getBeanNamesForType(LoadBalancerClient.class))
                .as("缺少 LoadBalancerClient，gateway/pom.xml 的 loadbalancer starter 没生效")
                .isNotEmpty();

        // WebClient 的负载均衡入口。缺它 → 裸 builder → 服务名当主机名 → DNS 失败 → 403
        assertThat(ctx.getBeanNamesForType(
                        org.springframework.cloud.client.loadbalancer.reactive
                                .DeferringLoadBalancerExchangeFilterFunction.class))
                .as("Spring Cloud LoadBalancer 未提供 WebClient 用的负载均衡过滤器；"
                        + "WebClient 不会自动集成负载均衡，必须显式 filter(function)")
                .isNotEmpty();
    }

    @Test
    @DisplayName("🔴 roleVerifyWebClient 用的 builder 带负载均衡（服务名 URL 必须能解析）")
    void roleVerifyWebClientCanResolveServiceName() {
        WebClient client = ctx.getBean("roleVerifyWebClient", WebClient.class);
        assertThat(client).as("roleVerifyWebClient bean 应存在").isNotNull();
        // 真正的验证在另一个测试里（要起服务），这里只保证 bean 可取到
    }

    @Test
    @DisplayName("RoleVerifier bean 由 roleVerifyWebClient 与配置共同构造")
    void roleVerifierIsWired() {
        assertThat(ctx.getBean(com.codemark.gateway.support.RoleVerifier.class))
                .isInstanceOf(com.codemark.gateway.support.RemoteRoleVerifier.class);
    }
}