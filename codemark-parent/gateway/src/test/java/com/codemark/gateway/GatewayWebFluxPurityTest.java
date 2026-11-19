package com.codemark.gateway;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关 WebFlux 纯净度守卫（Day4 红线 + Day34 T1 的验收点）。
 *
 * <p>网关一旦在类路径上出现 {@code spring-webmvc}，Spring Boot 会把应用判成 SERVLET，
 * Gateway 的 {@code @ConditionalOnWebApplication(REACTIVE)} 自动配置全部不生效。
 * 症状不是启动失败，而是<b>所有路由 404</b> —— 看起来像路由写错了，实际是栈被换了。</p>
 *
 * <p>Day34 加 Sentinel 依赖时，{@code spring-cloud-starter-alibaba-sentinel} 会传递
 * {@code sentinel-spring-webmvc-6x-adapter}，这个适配器本身依赖 {@code spring-webmvc}
 * （provided，不传递）。本测试直接断言 MVC 的核心类不在类路径上，
 * 比人工看依赖树更早、更稳定地发现「provided 被谁改成了 compile」。</p>
 *
 * <p>回归测试：现在就应该绿。</p>
 */
class GatewayWebFluxPurityTest {

    @Test
    @DisplayName("类路径上不能有 DispatcherServlet（否则网关会被判成 SERVLET，路由全 404）")
    void springMvcMustNotBeOnClasspath() {
        boolean servletStackPresent = ClassUtils.isPresent(
                "org.springframework.web.servlet.DispatcherServlet", getClass().getClassLoader());

        assertThat(servletStackPresent)
                .as("检测到 spring-webmvc：Day34 加 Sentinel 依赖时必须排除 Servlet 适配器，"
                        + "否则网关会以 SERVLET 启动，所有路由静默 404")
                .isFalse();
    }

    @Test
    @DisplayName("WebFlux 必须在类路径上（反向对照，防止把网关改成阻塞栈）")
    void webFluxMustBeOnClasspath() {
        assertThat(ClassUtils.isPresent(
                "org.springframework.web.reactive.function.server.RouterFunction", getClass().getClassLoader()))
                .as("网关依赖的是 spring-cloud-starter-gateway（WebFlux），这里必须存在")
                .isTrue();
    }
}
