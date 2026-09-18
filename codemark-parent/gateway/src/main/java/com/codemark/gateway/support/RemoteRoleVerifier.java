package com.codemark.gateway.support;

import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.auth.RoleVerifyResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.Objects;

/**
 * 通过服务发现调用 user-service 的内部接口查库，拿到当前真实角色。
 *
 * <p>为什么是内部接口而不是网关直连数据库：网关不该持有业务库连接，
 * 否则每次加字段都要动网关。这个接口不经过网关路由（只映射 /api/**），
 * 外部访问不到，容器网络隔离后更彻底（Day37）。</p>
 *
 * <p>超时由调用方（过滤器）统一控制，这里不做重试 —— 权限校验失败必须 fast-fail，
 * 重试只会把 403 拖成超时。</p>
 */
@Slf4j
public class RemoteRoleVerifier implements RoleVerifier {

    private final WebClient webClient;
    private final String serviceName;
    private final String path;

    public RemoteRoleVerifier(WebClient webClient, String serviceName, String path) {
        this.webClient = Objects.requireNonNull(webClient, "webClient 不能为空");
        this.serviceName = serviceName;
        this.path = path;
    }

    @Override
    public Mono<RoleSnapshot> load(Long userId) {
        if (userId == null) {
            return Mono.error(new RoleVerificationException("userId 为空，无法校验角色"));
        }
        return webClient.get()
                .uri("http://" + serviceName + path, userId)
                .accept(MediaType.APPLICATION_JSON)
                .exchangeToMono(response -> {
                    if (!response.statusCode().is2xxSuccessful()) {
                        return Mono.error(new RoleVerificationException(
                                "角色查询接口返回 " + response.statusCode()));
                    }
                    return response.bodyToMono(RoleVerifyResponse.class);
                })
                .map(response -> {
                    if (response == null || !response.isSuccessful()) {
                        throw new RoleVerificationException("角色查询接口响应非法");
                    }
                    RoleSnapshot snapshot = response.getData();
                    if (!Objects.equals(snapshot.getUserId(), userId)) {
                        // 返回的人和请求的人不是同一个，说明链路被串了，必须拒绝
                        throw new RoleVerificationException("角色查询返回的用户与请求用户不一致");
                    }
                    if (snapshot.getRoles() == null) {
                        snapshot.setRoles(java.util.List.of());
                    }
                    return snapshot;
                });
    }
}
