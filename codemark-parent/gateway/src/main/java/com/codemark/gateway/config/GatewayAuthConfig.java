package com.codemark.gateway.config;

import com.codemark.common.utils.JwtUtils;
import com.codemark.gateway.support.RemoteRoleVerifier;
import com.codemark.gateway.support.RoleVerifier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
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
     * <p>Builder 取自容器：Spring Cloud LoadBalancer 会给它加上负载均衡过滤器，
     * 因此 {@code http://user-service/...} 这种以服务名为 host 的 URL 才能解析。</p>
     */
    @Bean
    public WebClient roleVerifyWebClient(ObjectProvider<WebClient.Builder> builderProvider) {
        WebClient.Builder builder = builderProvider.getIfAvailable(WebClient::builder);
        return builder.build();
    }

    @Bean
    public RoleVerifier roleVerifier(WebClient roleVerifyWebClient, AuthProperties props) {
        return new RemoteRoleVerifier(roleVerifyWebClient,
                props.getRoleVerifyService(),
                props.getRoleVerifyPath());
    }
}
