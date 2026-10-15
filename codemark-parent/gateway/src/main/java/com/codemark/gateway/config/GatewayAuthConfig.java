package com.codemark.gateway.config;

import com.codemark.common.utils.JwtUtils;
import com.codemark.gateway.support.RemoteRoleVerifier;
import com.codemark.gateway.support.RoleVerifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.reactive.DeferringLoadBalancerExchangeFilterFunction;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 网关鉴权相关 Bean。
 *
 * <p>JwtUtils 在这里显式注册而不是靠组件扫描：网关只扫 com.codemark.gateway，
 * 若去扫 common 包会把 MVC 配置类（WebConfig 等）拖进 WebFlux 上下文，
 * 而 spring-webmvc 并不在网关依赖里，启动会以 NoClassDefFoundError 结束。</p>
 */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class GatewayAuthConfig {

    @Bean
    public JwtUtils jwtUtils(@Value("${jwt.secret}") String secret,
                             @Value("${jwt.expire}") long expire) {
        return new JwtUtils(secret, expire);
    }

    /**
     * 角色校验用的 WebClient。
     *
     * <h3>🔴 为什么必须显式调 {@code .loadBalancer}</h3>
     * <p>本方法原先的注释是「Spring Cloud LoadBalancer 会给它加上负载均衡过滤器」，
     * <b>这个假设是错的</b>，而且它导致后台全部接口 403（Day26）。</p>
     *
     * <p>事实：负载均衡<b>只对 {@code RestTemplate} 自动生效</b>。
     * {@code WebClient.Builder} 必须显式 {@code .loadBalancer(...)} ——
     * 官方文档在「WebClient 集成」一节专门说明了这个不对称。</p>
     *
     * <p>失败链条特别隐蔽，因为每一步都不报错：
     * <ol>
     *   <li>容器里没有带负载均衡的 builder → {@code getIfAvailable} <b>静默</b>回退到
     *       {@code WebClient::builder}（这正是 ObjectProvider 的设计意图，不该报错）；</li>
     *   <li>{@code http://user-service/internal/...} 里user-service 被当主机名 → DNS 解析失败；</li>
     *   <li>过滤器按<b>fail-close</b> 设计返回 403「权限校验失败，请稍后重试」——
     *       fail-close 本身是对的（放行=越权），但它把「基础设施不通」
     *       和「真没权限」<b>压成了同一个 403</b>。</li>
     * </ol>
     *
     * <p>为什么两层单测都抓不到：{@code RemoteRoleVerifierTest} 用 mock WebClient，
     * URL 怎么拼都能过；{@code AuthGlobalFilterTest} 注入的是 mock RoleVerifier，
     * 根本不碰网络。<b>这是装配期的事实，只有 @SpringBootTest 看得见。</b>
     * 见 {@code RoleVerifyWebClientWiringTest}。</p>
     *
     * <p>⚠️ {@code ReactiveLoadBalancer} 用 {@code ObjectProvider} 取并有默认值：
     * 万一 loadbalancer starter 被误删，这里会<b>退化</b>成裸 builder 而不启动失败 ——
     * 那正是本 bug 的形态。<b>宁可启动就报错</b>，所以下面把缺 bean 视为致命。</p>
     */
    @Bean
    public WebClient roleVerifyWebClient(
            ObjectProvider<DeferringLoadBalancerExchangeFilterFunction> lbFilter) {
        DeferringLoadBalancerExchangeFilterFunction function = lbFilter.getIfAvailable();
        if (function == null) {
            // 显式失败，而不是静默退化 —— 这个 bug 静默退化了很久
            throw new IllegalStateException(
                    "找不到 DeferringLoadBalancerExchangeFilterFunction，无法解析服务名 URL。"
                            + "检查 gateway/pom.xml 是否还有 spring-cloud-starter-loadbalancer，"
                            + "以及是否误用了裸 WebClient.builder()（它不做负载均衡，"
                            + "会把 user-service 当主机名，导致 /api/admin/** 全部 403）。");
        }
        return WebClient.builder().filter(function).build();
    }

    @Bean
    public RoleVerifier roleVerifier(WebClient roleVerifyWebClient, AuthProperties props) {
        return new RemoteRoleVerifier(roleVerifyWebClient,
                props.getRoleVerifyService(),
                props.getRoleVerifyPath());
    }
}
