package com.codemark.common.utils;

import com.codemark.common.auth.JwtPayload;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.security.SignatureException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * JWT 工具类测试。
 *
 * <p>重点不是「能生成」，而是「过期和伪造必须能被识别出来」——
 * 这两条决定了网关过滤器接得住接不住。</p>
 */
class JwtUtilsTest {

    private static final String SECRET = "codemark-day08-test-secret-key-0123456789";
    private static final Long USER_ID = 1001L;

    private final JwtUtils jwtUtils = new JwtUtils(SECRET, 7200L);

    @Test
    @DisplayName("生成后可解析回 userId 与角色")
    void should_round_trip_user_id_and_roles() {
        String token = jwtUtils.generateToken(USER_ID, List.of("user", "admin"));

        JwtPayload payload = jwtUtils.parse(token);

        assertThat(payload.getUserId()).isEqualTo(USER_ID);
        assertThat(payload.getRoles()).containsExactly("user", "admin");
    }

    @Test
    @DisplayName("签发到过去时间的 token 解析时抛 ExpiredJwtException（不会返回 null）")
    void should_throw_for_expired_token() {
        String expired = jwtUtils.generateToken(USER_ID, List.of("user"), -60);

        assertThatThrownBy(() -> jwtUtils.parse(expired))
                .isInstanceOf(ExpiredJwtException.class);
        assertThat(jwtUtils.validateToken(expired)).isFalse();
    }

    @Test
    @DisplayName("其他密钥签发的 token 解析时抛 SignatureException")
    void should_throw_for_foreign_signed_token() {
        String foreign = new JwtUtils("another-secret-key-that-is-long-enough-001", 7200L)
                .generateToken(USER_ID, List.of("admin"));

        assertThatThrownBy(() -> jwtUtils.parse(foreign))
                .isInstanceOf(SignatureException.class);
        assertThat(jwtUtils.validateToken(foreign)).isFalse();
    }

    @Test
    @DisplayName("空/畸形 token 一律判定为无效，不抛未知异常")
    void should_treat_blank_or_malformed_token_as_invalid() {
        assertThat(jwtUtils.validateToken(null)).isFalse();
        assertThat(jwtUtils.validateToken("")).isFalse();
        assertThat(jwtUtils.validateToken("not.a.jwt")).isFalse();
    }

    @Test
    @DisplayName("未带角色时解析出空角色列表，而不是 null")
    void should_return_empty_roles_when_absent() {
        String token = jwtUtils.generateToken(USER_ID, null);

        assertThat(jwtUtils.parse(token).getRoles()).isEmpty();
    }

    @Test
    @DisplayName("向后兼容：单参数生成 + 取 userId")
    void should_support_legacy_single_argument_api() {
        String token = jwtUtils.generateToken(USER_ID);

        assertThat(jwtUtils.getUserIdFromToken(token)).isEqualTo(USER_ID);
        assertThat(jwtUtils.parse(token).getRoles()).containsExactly("user");
    }
}
