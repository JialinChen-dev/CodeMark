package com.codemark.common.utils;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.JwtPayload;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/**
 * JWT 工具类（生成 / 解析 / 校验）。
 *
 * <p>不再是 @Component：本类被网关（WebFlux，不扫 common 包）与业务服务共用，
 * 由各自模块的 {@code JwtConfig} 显式注册成 Bean，避免组件扫描把 MVC 配置类带进网关。
 * 密钥来自配置，不写死在代码里。</p>
 *
 * <p>关键认知：token 过期时 JJWT 是<b>抛异常</b>（{@code ExpiredJwtException}），
 * 不会让解析方法返回 null。所以 {@code if (userId == null)} 拦不住过期请求，
 * 必须 catch —— 否则用户看到的是 500 而不是 401。</p>
 */
public class JwtUtils {

    private static final String CLAIM_ROLES = "roles";

    private final SecretKey key;
    private final long expireSeconds;

    /**
     * @param secret        HS256 密钥，至少 32 字节
     * @param expireSeconds 有效期（秒）
     */
    public JwtUtils(String secret, long expireSeconds) {
        byte[] secretBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < 32) {
            throw new IllegalArgumentException("JWT 密钥长度必须不少于 32 字节，当前为 " + secretBytes.length);
        }
        this.key = Keys.hmacShaKeyFor(secretBytes);
        this.expireSeconds = expireSeconds;
    }

    /**
     * 生成 token（默认角色 user）
     */
    public String generateToken(Long userId) {
        return generateToken(userId, List.of(AuthHeaders.ROLE_USER));
    }

    /**
     * 生成 token，带角色声明
     */
    public String generateToken(Long userId, Collection<String> roles) {
        return generateToken(userId, roles, expireSeconds);
    }

    /**
     * 生成 token（可指定有效期）
     *
     * @param expireSeconds 可为负数，用于造「过去时间签发」的过期 token 做测试
     */
    public String generateToken(Long userId, Collection<String> roles, long expireSeconds) {
        if (userId == null) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        Date now = new Date();
        JwtBuilder builder = Jwts.builder()
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireSeconds * 1000L));

        List<String> roleList = normalizeRoles(roles);
        if (!roleList.isEmpty()) {
            builder.claim(CLAIM_ROLES, roleList);
        }
        return builder.signWith(key).compact();
    }

    /**
     * 解析 token。过期 / 签名错误 / 格式错误一律抛 {@link JwtException} 或
     * {@link IllegalArgumentException}，调用方必须 catch 后转成 401。
     */
    public JwtPayload parse(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("token 为空");
        }
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();

        JwtPayload payload = new JwtPayload();
        payload.setUserId(claims.getSubject() == null ? null : Long.parseLong(claims.getSubject()));
        payload.setRoles(toRoles(claims.get(CLAIM_ROLES)));
        return payload;
    }

    /** 兼容旧调用：只取 userId */
    public Long getUserIdFromToken(String token) {
        return parse(token).getUserId();
    }

    /** 兼容旧调用：只判断有效性 */
    public boolean validateToken(String token) {
        try {
            parse(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    public long getExpireSeconds() {
        return expireSeconds;
    }

    private static List<String> normalizeRoles(Collection<String> roles) {
        if (roles == null) {
            return List.of();
        }
        return roles.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    private static List<String> toRoles(Object claimValue) {
        if (claimValue == null) {
            return new ArrayList<>();
        }
        if (claimValue instanceof Collection<?> collection) {
            List<String> roles = new ArrayList<>();
            for (Object item : collection) {
                if (item != null) {
                    roles.add(String.valueOf(item));
                }
            }
            return roles;
        }
        if (claimValue instanceof String text && !text.isBlank()) {
            return List.of(text.split(","));
        }
        return new ArrayList<>();
    }
}
