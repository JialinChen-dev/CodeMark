package com.codemark.gateway.support;

import com.codemark.common.auth.RoleSnapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 第二层查库的远程校验器测试。
 *
 * <p>Seam：RemoteRoleVerifier.load(userId)。
 * Mock 依赖：WebClient 的 exchangeFunction（不启真实 HTTP，也不启 Nacos）。</p>
 */
class RemoteRoleVerifierTest {

    private static final Long USER_ID = 1001L;

    @Test
    @DisplayName("解析 user-service 返回的角色快照，并请求正确的内部地址")
    void should_parse_snapshot_and_hit_internal_endpoint() {
        AtomicReference<URI> requested = new AtomicReference<>();
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> {
                    requested.set(request.url());
                    return Mono.just(ClientResponse.create(HttpStatus.OK)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body("{\"code\":200,\"msg\":\"success\",\"data\":{\"userId\":1001,\"roles\":[\"admin\"],\"enabled\":true}}")
                            .build());
                })
                .build();
        RemoteRoleVerifier verifier = new RemoteRoleVerifier(webClient, "user-service",
                "/internal/users/{userId}/roles");

        RoleSnapshot snapshot = verifier.load(USER_ID).block();

        assertThat(snapshot.getUserId()).isEqualTo(USER_ID);
        assertThat(snapshot.getRoles()).containsExactly("admin");
        assertThat(snapshot.isEnabled()).isTrue();
        assertThat(requested.get().getHost()).isEqualTo("user-service");
        assertThat(requested.get().getPath()).isEqualTo("/internal/users/1001/roles");
    }

    @Test
    @DisplayName("user-service 返回非 2xx → 校验失败（fail-close）")
    void should_fail_when_user_service_returns_error_status() {
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build()))
                .build();
        RemoteRoleVerifier verifier = new RemoteRoleVerifier(webClient, "user-service",
                "/internal/users/{userId}/roles");

        assertThatThrownBy(() -> verifier.load(USER_ID).block())
                .isInstanceOf(RoleVerificationException.class);
    }

    @Test
    @DisplayName("返回的用户与请求用户不一致 → 校验失败，防止串号放行")
    void should_fail_when_user_id_mismatch() {
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("{\"code\":200,\"msg\":\"success\",\"data\":{\"userId\":9999,\"roles\":[\"admin\"],\"enabled\":true}}")
                        .build()))
                .build();
        RemoteRoleVerifier verifier = new RemoteRoleVerifier(webClient, "user-service",
                "/internal/users/{userId}/roles");

        assertThatThrownBy(() -> verifier.load(USER_ID).block())
                .isInstanceOf(RoleVerificationException.class);
    }

    @Test
    @DisplayName("响应体缺 data 或业务码非 200 → 校验失败")
    void should_fail_when_body_is_not_successful_result() {
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("{\"code\":500,\"msg\":\"内部错误\",\"data\":null}")
                        .build()))
                .build();
        RemoteRoleVerifier verifier = new RemoteRoleVerifier(webClient, "user-service",
                "/internal/users/{userId}/roles");

        assertThatThrownBy(() -> verifier.load(USER_ID).block())
                .isInstanceOf(RoleVerificationException.class);
    }
}
