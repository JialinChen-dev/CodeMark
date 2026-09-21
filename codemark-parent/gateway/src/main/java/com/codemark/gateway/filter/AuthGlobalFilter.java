package com.codemark.gateway.filter;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.JwtPayload;
import com.codemark.common.auth.PublicPaths;
import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.result.Result;
import com.codemark.common.utils.JwtUtils;
import com.codemark.gateway.config.AuthProperties;
import com.codemark.gateway.support.RoleVerificationException;
import com.codemark.gateway.support.RoleVerifier;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.Objects;

/**
 * 网关全局鉴权过滤器
 *   判：路径白名单 + OPTIONS 预检，命中直接放行（只分流，不产生出口）
 *   取：从 Authorization 剥离 Bearer 前缀拿 token
 *   验：真伪 + 过期；管理员路径再走第二层查库校验角色
 *   净：先删掉客户端可能伪造的身份头，再用网关解析出的结果覆写
 *   转：带上可信产物放行给下游
 *顺序铁律：后一步的输入是前一步的产物，不能乱序。
 *
 *两条安全默认值：配置维度 deny by default（没配白名单就拒绝），
 * 异常维度 fail-close（出错时拒绝而不是放行）。
 *
 * 注意：网关是 WebFlux，{@code @RestControllerAdvice} 在这里不生效，
 * 401/403 的 JSON 必须手写，并设置状态码与 Content-Type。
 */
@Slf4j
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private final AuthProperties props;
    private final JwtUtils jwtUtils;
    private final RoleVerifier roleVerifier;
    private final ObjectMapper objectMapper;

    public AuthGlobalFilter(AuthProperties props,
                            JwtUtils jwtUtils,
                            RoleVerifier roleVerifier,
                            ObjectMapper objectMapper) {
        this.props = props;
        this.jwtUtils = jwtUtils;
        this.roleVerifier = roleVerifier;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path;
        try {
            path = normalize(request.getURI().getPath());

            // ① 判：这个请求归我管吗 —— 公开路径由 common 的 PublicPaths 单一事实源判定
            if (isPublic(request, path)) {
                return chain.filter(exchange);
            }
            // CORS 预检是 OPTIONS 且不带任何自定义头（含 Authorization），必须放行
            if (props.isAllowOptions() && HttpMethod.OPTIONS == request.getMethod()) {
                return chain.filter(exchange);
            }

            // ② 取：把凭证拿出来
            String token = resolveToken(request);
            if (token == null) {
                return unauthorized(exchange, "未提供登录凭证，请先登录");
            }

            // ③ 验：真伪 + 过期
            JwtPayload payload;
            try {
                payload = jwtUtils.parse(token);
            } catch (ExpiredJwtException e) {
                return unauthorized(exchange, "登录已过期，请重新登录");
            } catch (JwtException | IllegalArgumentException e) {
                return unauthorized(exchange, "登录凭证无效");
            }
            if (payload == null || payload.getUserId() == null) {
                return unauthorized(exchange, "登录凭证无效");
            }

            boolean adminPath = isAdminPath(path);

            // 非高危路径：直接放行，不查库（高频接口不能每请求打一次数据库）
            if (!adminPath) {
                return chain.filter(exchange.mutate()
                        .request(clean(request, payload.getUserId(), payload.getRoles(), false))
                        .build());
            }

            // 降级开关：只在应急时关闭，此时退化为只信 token 声明
            if (!props.isRoleVerificationEnabled()) {
                if (!payload.hasRole(AuthHeaders.ROLE_ADMIN)) {
                    return forbidden(exchange, "需要管理员权限");
                }
                return chain.filter(exchange.mutate()
                        .request(clean(request, payload.getUserId(), payload.getRoles(), false))
                        .build());
            }

            // 第二层：查库。token 里的角色只当提示，库里的才是权威
            // —— 降权后旧 token 立刻失效，提权后旧 token 立刻可用
            Long userId = payload.getUserId();
            return roleVerifier.load(userId)
                    .timeout(Duration.ofMillis(props.getRoleVerifyTimeoutMs()))
                    .onErrorMap(error -> new RoleVerificationException("角色二次校验失败", error))
                    .flatMap(snapshot -> resolveAdminRequest(exchange, chain, request, userId, path, snapshot))
                    .onErrorResume(RoleVerificationException.class, error -> {
                        log.warn("管理员权限二次校验失败，userId={}, path={}, reason={}",
                                userId, path, error.getMessage());
                        return forbidden(exchange, "权限校验失败，请稍后重试");
                    });
        } catch (Exception e) {
            // fail-close：未预期异常也不能放行，更不能直接抛成 500（那是假警报）
            log.error("鉴权过滤器执行异常，按未认证处理", e);
            return unauthorized(exchange, "鉴权失败，请重新登录");
        }
    }

    private Mono<Void> resolveAdminRequest(ServerWebExchange exchange,
                                           GatewayFilterChain chain,
                                           ServerHttpRequest request,
                                           Long userId,
                                           String path,
                                           RoleSnapshot snapshot) {
        if (snapshot == null || !Objects.equals(snapshot.getUserId(), userId)) {
            log.warn("角色校验结果用户不匹配，userId={}, path={}", userId, path);
            return forbidden(exchange, "权限校验结果不匹配");
        }
        if (!snapshot.isEnabled()) {
            return unauthorized(exchange, "账号已被禁用");
        }
        if (!snapshot.hasRole(AuthHeaders.ROLE_ADMIN)) {
            return forbidden(exchange, "管理员权限已失效，请重新登录");
        }
        // 用查库得到的角色覆写，下游看到的是最新权力
        return chain.filter(exchange.mutate()
                .request(clean(request, userId, snapshot.getRoles(), true))
                .build());
    }

    @Override
    public int getOrder() {
        return FilterOrders.AUTH;
    }

    // ==================== ① 判 ====================

    /**
     * 公开路径按「方法 + 路径」判定：GET /api/content/contents 公开，
     * POST 同路径（发布内容）仍要登录 —— 此前 yml 白名单只认路径，这里是口径收敛的收益。
     */
    private boolean isPublic(ServerHttpRequest request, String path) {
        return PublicPaths.isPublic(request.getMethod().name(), path);
    }

    private boolean isAdminPath(String path) {
        return matches(props.getAdminPaths(), path);
    }

    private boolean matches(Collection<String> patterns, String path) {
        if (patterns == null || patterns.isEmpty() || path == null) {
            return false;
        }
        for (String pattern : patterns) {
            if (pattern != null && PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 规范化路径，防止 {@code /api/user/login/../admin/audit} 这类穿越绕过白名单。
     */
    private String normalize(String rawPath) {
        if (!StringUtils.hasText(rawPath)) {
            return "";
        }
        String cleaned = StringUtils.cleanPath(rawPath);
        // cleanPath 会把 "/api/user/login/" 收敛成 "/api/user/login"，与白名单写法保持一致
        return cleaned;
    }

    // ==================== ② 取 ====================

    private String resolveToken(ServerHttpRequest request) {
        String header = request.getHeaders().getFirst(AuthHeaders.AUTHORIZATION);
        if (!StringUtils.hasText(header)) {
            return null;
        }
        // 只认 Bearer：没前缀的一律视为没带凭证，不做「好心兼容」
        if (!header.startsWith(AuthHeaders.BEARER_PREFIX)) {
            return null;
        }
        String token = header.substring(AuthHeaders.BEARER_PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }

    // ==================== ④ 净 ====================

    /**
     * 清掉不可信输入，再写入可信产物。
     *
     * <p>先 remove 再 set，不依赖框架的任何「默认覆盖」行为 —— 这类隐式行为
     * 换一版依赖就可能变，而它的失效方式是静默的。</p>
     */
    private ServerHttpRequest clean(ServerHttpRequest request,
                                    Long userId,
                                    Collection<String> roles,
                                    boolean rolesVerified) {
        ServerHttpRequest.Builder builder = request.mutate();
        for (String header : AuthHeaders.FORGEABLE_HEADERS) {
            builder.headers(headers -> headers.remove(header));
        }
        builder.header(AuthHeaders.X_USER_ID, String.valueOf(userId));
        builder.header(AuthHeaders.X_USER_ROLES, roles == null || roles.isEmpty()
                ? "" : String.join(",", roles));
        builder.header(AuthHeaders.X_ROLES_VERIFIED, String.valueOf(rolesVerified));
        return builder.build();
    }

    // ==================== 输出 ====================

    private Mono<Void> unauthorized(ServerWebExchange exchange, String msg) {
        return writeJson(exchange, HttpStatus.UNAUTHORIZED, 401, msg);
    }

    private Mono<Void> forbidden(ServerWebExchange exchange, String msg) {
        return writeJson(exchange, HttpStatus.FORBIDDEN, 403, msg);
    }

    private Mono<Void> writeJson(ServerWebExchange exchange, HttpStatus status, int code, String msg) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // 已提交就别再写，否则抛 "response already committed"
            return Mono.empty();
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8));
        DataBuffer buffer = response.bufferFactory().wrap(buildErrorBody(code, msg));
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 错误响应用 common 的 {@link Result} 序列化，跟下游服务的响应契约保持一致。
     * 手工拼串会漏掉换行、控制字符、非 ASCII 的转义，一旦 msg 里出现就会产出非法 JSON。
     *
     * <p>Result 只有 getter —— 那是「反序列化」的障碍，这里是「序列化」，只写不读，不受影响。</p>
     */
    byte[] buildErrorBody(int code, String msg) {
        try {
            return objectMapper.writeValueAsBytes(Result.fail(code, msg));
        } catch (JsonProcessingException e) {
            // 序列化失败也要给出合法报文，不能让客户端拿到空响应
            log.error("错误响应序列化失败，降级为最小报文", e);
            return ("{\"code\":" + code + ",\"data\":null}").getBytes(StandardCharsets.UTF_8);
        }
    }
}
