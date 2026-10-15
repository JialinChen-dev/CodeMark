package com.codemark.gateway.filter;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.JwtPayload;
import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.utils.JwtUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.codemark.gateway.config.AuthProperties;
import com.codemark.gateway.support.RoleVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 网关鉴权过滤器测试 —— 覆盖「判 → 取 → 验 → 净 → 转」五步。
 *
 * <p>测试 Seam：AuthGlobalFilter.filter(exchange, chain) 这个公开入口。
 * Mock 依赖：RoleVerifier（第二层查库）。JwtUtils 用真实例子，
 * 因为过期、签名错误必须靠真实 JWT 才能造出来，mock 出来的「过期」没意义。</p>
 *
 * <p>顺序说明：先测「不带 token → 401」（存在性验证），再测过期/角色（正确性验证）。
 * 过滤器没生效时，正确性用例会给出误导性结论。</p>
 */
class AuthGlobalFilterTest {

    private static final String SECRET = "codemark-day08-test-secret-key-0123456789";
    private static final long EXPIRE = 7200L;

    private static final Long USER_A = 1001L;
    private static final Long USER_B = 1002L;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JwtUtils jwtUtils;
    private AuthProperties props;
    private RoleVerifier roleVerifier;
    private AuthGlobalFilter filter;

    /** 记录真正被转发给下游的请求 */
    private final List<ServerWebExchange> forwarded = new ArrayList<>();

    @BeforeEach
    void setUp() {
        jwtUtils = new JwtUtils(SECRET, EXPIRE);
        props = new AuthProperties();
        // 公开路径由 common 的 PublicPaths 单一事实源决定，网关不再单独配置白名单
        props.setAdminPaths(List.of("/api/admin/**"));
        props.setAllowOptions(true);
        props.setRoleVerificationEnabled(true);
        props.setRoleVerifyTimeoutMs(2000);
        roleVerifier = mock(RoleVerifier.class);
        filter = new AuthGlobalFilter(props, jwtUtils, roleVerifier, MAPPER);
        forwarded.clear();
    }

    // ==================== ① 判：白名单 / 预检 ====================

    @Test
    @DisplayName("公开路径无需 token 直接放行")
    void should_pass_through_whitelist_without_token() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/login", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
        verify(roleVerifier, never()).load(anyLong());
    }

    @Test
    @DisplayName("Ant 风格占位符：GET /api/content/contents/* 公开")
    void should_match_ant_pattern_whitelist() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/content/contents/9527", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
    }

    @Test
    @DisplayName("公开路径限定方法：GET 公开，但 POST 同路径（发布内容）必须登录")
    void should_require_auth_when_method_not_public() {
        MockServerWebExchange exchange = exchange(HttpMethod.POST, "/api/content/contents", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("CORS 预检 OPTIONS 不带凭证时必须放行，否则前端报跨域错误")
    void should_pass_through_options_preflight() {
        MockServerWebExchange exchange = exchange(HttpMethod.OPTIONS, "/api/user/me", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
    }

    @Test
    @DisplayName("路径穿越不能绕过白名单：/api/user/login/../admin/audit 不是白名单")
    void should_not_bypass_whitelist_by_path_traversal() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/login/../admin/audit", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("整段放开的公开路径也不能被穿越借用：/internal/foo/../../admin/audit 必须拦下")
    void should_not_bypass_wildcard_whitelist_by_path_traversal() {
        // Ant 的 ** 会匹配任意层级（含 ../），所以必须先规范化路径再匹配：
        // 规范化后是 /api/admin/audit，已经跳出 /internal/** 的范围。
        // 去掉 normalize() 这一步，本用例就会变红。
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/internal/foo/../../admin/audit", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("正常访问整段放开的公开路径仍然放行（防止规范化误伤）")
    void should_allow_normal_wildcard_whitelist_path() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/internal/users/42/roles", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
    }

    // ==================== 公开路径的「身份可选」（Day14 修复） ====================
    //
    // 这一段有独立存在的理由：修复前公开路径直接 chain.filter 放行、一个身份头都不注入，
    // 于是下游 UserContext 恒为空，requireVisible 里「作者本人 / 管理员」两个分支永远走不到
    // —— 表现为作者本人看不了自己刚发布的待审核稿。当时 27 个用例全绿，
    // 因为没有任何一个用例断言过「公开路径转发给下游的请求里有没有身份头」。
    // 下面 5 个用例就是补上这个盲区。

    @Test
    @DisplayName("公开路径带有效 token 时必须注入身份：作者才看得了自己的待审核稿")
    void should_inject_identity_on_public_path_when_token_present() {
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/content/contents/9527", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        ServerHttpRequest forwardedRequest = forwarded.get(0).getRequest();
        assertThat(forwardedRequest.getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_A));
        // 公开路径不做查库二次校验，角色只来自 token 声明，必须标 false 供下游判断可信度
        assertThat(forwardedRequest.getHeaders().getFirst(AuthHeaders.X_ROLES_VERIFIED))
                .isEqualTo("false");
        verify(roleVerifier, never()).load(anyLong());
    }

    @Test
    @DisplayName("公开路径无 token 时按匿名放行，不给下游任何身份头")
    void should_not_inject_identity_on_public_path_when_anonymous() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/content/contents/9527", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID)).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    @DisplayName("公开路径匿名请求伪造身份头必须被清掉（放行 ≠ 不设防）")
    void should_strip_forged_identity_headers_on_anonymous_public_request() {
        // 大小写变体和 X-Uid 都要列：HttpHeaders 的读是大小写不敏感的，
        // 但 remove 是精确匹配，只删标准写法会被变体绕过且完全静默
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/content/contents/9527")
                        .header(AuthHeaders.X_USER_ID, String.valueOf(USER_B))
                        .header("x-user-id", String.valueOf(USER_B))
                        .header("X-Uid", String.valueOf(USER_B))
                        .build());

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        HttpHeaders headers = forwarded.get(0).getRequest().getHeaders();
        assertThat(headers.getFirst(AuthHeaders.X_USER_ID)).isNull();
        assertThat(headers.getFirst("X-Uid")).isNull();
    }

    @Test
    @DisplayName("公开路径带损坏 token：按匿名放行，但仍然要清掉伪造头")
    void should_fall_back_to_anonymous_when_token_invalid_on_public_path() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/content/contents/9527")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token")
                        .header(AuthHeaders.X_USER_ID, String.valueOf(USER_B))
                        .build());

        filter.filter(exchange, capturingChain()).block();

        // 关键：不能因为凭证坏了就拒绝匿名浏览
        assertThat(forwarded).hasSize(1);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
        // 但也不能因为走了匿名分支就放过伪造头
        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID)).isNull();
    }

    @Test
    @DisplayName("公开路径带 token 时伪造头被覆写：以 token 解出的身份为准")
    void should_override_forged_identity_with_token_identity_on_public_path() {
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/content/contents/9527")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(AuthHeaders.X_USER_ID, String.valueOf(USER_B))
                        .build());

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_A));
    }

    // ==================== ② 取：Bearer 剥离 ====================

    @Test
    @DisplayName("不带 token 访问受保护接口返回 401（存在性验证，最先跑）")
    void should_return_401_when_token_missing() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", null, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(bodyOf(exchange)).contains("\"code\":401");
    }

    @Test
    @DisplayName("没有 Bearer 前缀的裸 token 视为未提供凭证")
    void should_reject_token_without_bearer_prefix() {
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/user/me")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .build());

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== ③ 验：真伪 + 过期 ====================

    @Test
    @DisplayName("过期 token 返回 401，不能退化成 500（JJWT 抛异常而非返回 null）")
    void should_return_401_for_expired_token() {
        String expired = jwtUtils.generateToken(USER_A, List.of("user"), -60);
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", expired, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(bodyOf(exchange)).contains("过期");
    }

    @Test
    @DisplayName("签名被篡改的 token 返回 401")
    void should_return_401_for_tampered_signature() {
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("A") ? "B" : "A") + "=";
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", tampered, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("用另一把密钥签发的 token 返回 401")
    void should_return_401_for_token_signed_by_other_secret() {
        String foreign = new JwtUtils("another-secret-key-that-is-long-enough-001", EXPIRE)
                .generateToken(USER_A, List.of("admin"));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", foreign, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("畸形 token 返回 401 而不是 500")
    void should_return_401_for_malformed_token() {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", "not.a.jwt", null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== ④ 净：覆写伪造头 ====================

    @Test
    @DisplayName("有效 token 放行，并注入网关解析出的 userId")
    void should_forward_with_real_user_id() {
        // ⚠️ 这条初版不需要 stub —— 那时普通路径完全不查库。
        // Day24 起普通路径会查一次库验「没被禁用」，所以要显式 stub。
        // 刻意写出来而不是靠 setUp 统一 stub：被 stub 的前置条件应该看得见。
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.just(snapshot(USER_A, List.of("user"), true)));
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_A));
    }

    @Test
    @DisplayName("客户端伪造 X-User-Id / X-User-Role 必须被覆写，不能透传给下游")
    void should_overwrite_forged_identity_headers() {
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.just(snapshot(USER_A, List.of("user"), true)));
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get("/api/user/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(AuthHeaders.X_USER_ID, "9999")
                .header("X-Uid", "9999")
                .header("X-User-Role", "admin")
                .header(AuthHeaders.X_ROLES_VERIFIED, "true");
        MockServerWebExchange exchange = MockServerWebExchange.from(builder.build());

        filter.filter(exchange, capturingChain()).block();

        HttpHeaders forwardedHeaders = forwarded.get(0).getRequest().getHeaders();
        // 肯定性断言：不是「不是 9999」，而是「确实是 1001」
        assertThat(forwardedHeaders.getFirst(AuthHeaders.X_USER_ID)).isEqualTo(String.valueOf(USER_A));
        assertThat(forwardedHeaders.getFirst("X-Uid")).isNull();
        assertThat(forwardedHeaders.getFirst("X-User-Role")).isNull();
        assertThat(forwardedHeaders.getFirst(AuthHeaders.X_USER_ROLES)).doesNotContain("admin");
        assertThat(forwardedHeaders.getFirst(AuthHeaders.X_ROLES_VERIFIED)).isEqualTo("false");
    }

    @Test
    @DisplayName("两个账号各拿各的 token，不会串号（单账号测试是假通过）")
    void should_not_mix_up_users() {
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.just(snapshot(USER_A, List.of("user"), true)));
        when(roleVerifier.load(USER_B))
                .thenReturn(Mono.just(snapshot(USER_B, List.of("user"), true)));
        MockServerWebExchange exchangeA = exchange(HttpMethod.GET, "/api/user/me",
                jwtUtils.generateToken(USER_A, List.of("user")), null);
        MockServerWebExchange exchangeB = exchange(HttpMethod.GET, "/api/user/me",
                jwtUtils.generateToken(USER_B, List.of("user")), null);

        filter.filter(exchangeA, capturingChain()).block();
        filter.filter(exchangeB, capturingChain()).block();

        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_A));
        assertThat(forwarded.get(1).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_B));
    }

    /**
     * ⚠️ 这条测试的<b>结论在今天被推翻了</b>，原因值得留着。
     *
     * <p>初版写的是「普通接口不查库，避免每个请求都打数据库」——
     * 那时它是对的：非后台路径不需要角色，token 里的声明够用，
     * 每个请求打一次库纯粹是浪费。</p>
     *
     * <p>但 Day24 加了「禁用用户」之后，这个前提塌了：
     * 契约 4.4 第 8 条要求禁用立刻生效，而「不查库」意味着
     * <b>管理员点了禁用，被禁用用户的旧 token 还能再活 2 小时</b>
     * （JWT 有效期到点为止）。管理员界面全绿，人还在用，
     * 而且没有任何日志 —— 这类「静默的假成功」比崩溃更难发现。</p>
     *
     * <p>所以现在普通接口也要查一次库，但<b>只用来验 status</b>：
     * 角色仍然信任 token 声明（省掉的不只是数据库，还有降权即时生效那个已
     * 有的 admin 路径逻辑）。也就是说这是一次「窄查」，
     * 不是把 admin 路径的整套判定搬过来。</p>
     */
    @Test
    @DisplayName("普通接口也要查库验 status —— 禁用后旧 token 必须立刻失效")
    void normalPathStillChecksDisabledStatus() {
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.just(snapshot(USER_A, List.of("user"), false)));

        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me",
                jwtUtils.generateToken(USER_A, List.of("user")), null);

        filter.filter(exchange, capturingChain()).block();

        // 被禁用 → 401，且请求绝不能到达下游
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(401);
        verify(roleVerifier).load(USER_A);
    }

    /**
     * 反面对照：<b>没被禁用</b>时必须正常放行，且身份照常注入。
     *
     * <p>没有这条，上面那条可能因为「一律拒绝」而通过 ——
     * 那等于把所有用户都踢下线，比原 bug 更糟。</p>
     */
    @Test
    @DisplayName("普通接口：账号正常 → 放行，身份照常注入（不是一律拒绝）")
    void normalPathPassesWhenEnabled() {
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.just(snapshot(USER_A, List.of("user"), true)));

        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me",
                jwtUtils.generateToken(USER_A, List.of("user")), null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
        assertThat(forwarded).as("正常用户必须真的到达下游").hasSize(1);
        assertThat(forwarded.get(0).getRequest().getHeaders().getFirst(AuthHeaders.X_USER_ID))
                .isEqualTo(String.valueOf(USER_A));
    }

    /**
     * ⚠️ 查库失败时的行为必须<b>明确钉住</b>，不能靠猜。
     *
     * <p>后台路径是 fail-close（查不到就 403），因为放行等于越权。
     * 普通路径不一样：user-service 抖一下就把所有在线用户踢下线，
     * 代价太大。所以这里选 <b>fail-open：查库失败照常放行</b>，
     * 只在日志里 warn。</p>
     *
     * <p>这个不对称是刻意的，理由是<b>失效方向不同</b>：
     * 管理员路径 fail-open 的后果是「越权访问」；
     * 普通路径 fail-open 的后果是「被禁用的人多能用一会儿」——
     * 前者直接是安全问题，后者是体验问题。
     * 让安全问题与体验问题用同一套降级策略，才是真正的错。</p>
     */
    @Test
    @DisplayName("普通接口：查库失败 → 放行（fail-open），只记日志不踢人")
    void normalPathFailsOpenWhenVerifierUnavailable() {
        when(roleVerifier.load(USER_A))
                .thenReturn(Mono.error(new RuntimeException("user-service 不可用")));

        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me",
                jwtUtils.generateToken(USER_A, List.of("user")), null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded)
                .as("user-service 抖一下不该把全站在线用户踢下线")
                .hasSize(1);
    }

    // ==================== ⑤ 第二层查库：角色即时生效 ====================

    @Test
    @DisplayName("管理员路径：token 声称 admin 但数据库已降权为 user → 403（核心用例）")
    void should_reject_admin_path_when_db_downgraded_role() {
        // Given: token 是老 token，角色声明仍是 admin；库里已被降权
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.just(snapshot(USER_A, List.of("user"), true)));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        // When
        filter.filter(exchange, capturingChain()).block();

        // Then: 旧 token 不能继续行使管理员权力
        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(bodyOf(exchange)).contains("\"code\":403");
    }

    @Test
    @DisplayName("管理员路径：token 声称 user 但数据库已提权为 admin → 放行（提权即时生效）")
    void should_allow_admin_path_when_db_upgraded_role() {
        String token = jwtUtils.generateToken(USER_A, List.of("user"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.just(snapshot(USER_A, List.of("user", "admin"), true)));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        HttpHeaders headers = forwarded.get(0).getRequest().getHeaders();
        assertThat(headers.getFirst(AuthHeaders.X_USER_ROLES)).contains("admin");
        assertThat(headers.getFirst(AuthHeaders.X_ROLES_VERIFIED)).isEqualTo("true");
    }

    @Test
    @DisplayName("管理员路径：账号已被禁用 → 401，即使 token 还在有效期内")
    void should_reject_admin_path_when_account_disabled() {
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.just(snapshot(USER_A, List.of("admin"), false)));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(bodyOf(exchange)).contains("禁用");
    }

    @Test
    @DisplayName("管理员路径：查库失败必须 fail-close（403），绝不放行")
    void should_fail_close_when_role_verification_fails() {
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.error(new RuntimeException("user-service 不可用")));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("管理员路径：查库超时按失败处理（fail-close）")
    void should_fail_close_when_role_verification_timeout() {
        props.setRoleVerifyTimeoutMs(50);
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.never());
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block(Duration.ofSeconds(5));

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("管理员路径：查库返回的用户与 token 不一致时拒绝")
    void should_reject_when_verified_user_id_mismatch() {
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        when(roleVerifier.load(USER_A)).thenReturn(Mono.just(snapshot(USER_B, List.of("admin"), true)));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).isEmpty();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("关闭二次校验开关后按 token 声明判定（降级开关，仅应急用）")
    void should_fallback_to_token_claim_when_verification_disabled() {
        props.setRoleVerificationEnabled(false);
        String token = jwtUtils.generateToken(USER_A, List.of("admin"));
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/admin/users", token, null);

        filter.filter(exchange, capturingChain()).block();

        assertThat(forwarded).hasSize(1);
        verify(roleVerifier, never()).load(any());
    }

    // ==================== 响应契约 ====================

    @Test
    @DisplayName("错误响应必须能被 JSON 解析，且与 common 的 Result 契约一致")
    void should_emit_parseable_result_body() throws Exception {
        MockServerWebExchange exchange = exchange(HttpMethod.GET, "/api/user/me", null, null);

        filter.filter(exchange, capturingChain()).block();

        JsonNode body = MAPPER.readTree(bodyOf(exchange));
        assertThat(body.get("code").asInt()).isEqualTo(401);
        assertThat(body.get("msg").asText()).isNotBlank();
        assertThat(body.has("data")).isTrue();
    }

    @Test
    @DisplayName("msg 含引号/换行/反斜杠时响应仍是合法 JSON（手工拼串会在这里炸）")
    void should_escape_special_characters_in_error_body() throws Exception {
        String evil = "凭证无效：\"admin\"\\n 换行 \n\t 制表 中文";

        byte[] bytes = filter.buildErrorBody(403, evil);

        JsonNode body = MAPPER.readTree(bytes);
        assertThat(body.get("code").asInt()).isEqualTo(403);
        // 原样还原，说明是标准转义而不是被截断
        assertThat(body.get("msg").asText()).isEqualTo(evil);
    }

    // ==================== 辅助 ====================

    private MockServerWebExchange exchange(HttpMethod method, String path, String rawToken, String roleHeader) {
        MockServerHttpRequest.BaseBuilder<?> builder;
        if (method == HttpMethod.GET) {
            builder = MockServerHttpRequest.get(path);
        } else if (method == HttpMethod.OPTIONS) {
            builder = MockServerHttpRequest.options(path);
        } else {
            builder = MockServerHttpRequest.method(method, path);
        }
        if (rawToken != null) {
            builder = builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + rawToken);
        }
        if (roleHeader != null) {
            builder = builder.header(AuthHeaders.X_USER_ROLES, roleHeader);
        }
        return MockServerWebExchange.from(builder.build());
    }

    private GatewayFilterChain capturingChain() {
        return ex -> {
            forwarded.add(ex);
            return Mono.empty();
        };
    }

    private String bodyOf(MockServerWebExchange exchange) {
        return exchange.getResponse().getBodyAsString().block();
    }

    private RoleSnapshot snapshot(Long userId, List<String> roles, boolean enabled) {
        RoleSnapshot snapshot = new RoleSnapshot();
        snapshot.setUserId(userId);
        snapshot.setRoles(roles);
        snapshot.setEnabled(enabled);
        return snapshot;
    }

    @Test
    @DisplayName("解析出的载荷必须带 userId（防止空 subject 透传）")
    void payload_should_carry_user_id() {
        JwtPayload payload = jwtUtils.parse(jwtUtils.generateToken(USER_A, List.of("user")));

        assertThat(payload.getUserId()).isEqualTo(USER_A);
        assertThat(payload.getRoles()).containsExactly("user");
    }
}
