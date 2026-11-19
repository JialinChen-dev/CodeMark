package com.codemark.common.auth;

import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 公开（匿名可访问）接口的单一事实源：网关过滤器（WebFlux）与各服务的
 * {@code UserContextInterceptor}（Servlet）两个消费方共用。
 * 收敛前「哪些路径不用登录」散在三处（网关 yml white-list、common 硬编码的 BUILTIN_EXCLUDES、
 * 各服务 yml 的 extra-exclude-paths）且互不相认，曾导致「白名单从未生效」和
 * 「匿名接口被服务拦成 401」两次事故；现在改一个接口的匿名性只动这里。
 */
public final class PublicPaths {

    /**
     * 契约 3.8 弹幕 WebSocket 端点前缀（漂移点 P4）。
     *
     * <p>这个路径此前写在四处：网关路由（{@code gateway/application.yml}）、本类白名单、
     * interaction-service 的 STOMP 端点、前端 {@code useDanmakuSocket.ts}。
     * 改端点漏一处 → 网关 404，或匿名握手被判 401，或前端连到旧路径 ——
     * 三种症状互不相同，但都指向「路径没同步」。</p>
     *
     * <p>后端三处用这个常量收敛（网关那条 yml 引不到 Java 常量，由
     * {@code GatewayRouteOrderTest} 断言它与本常量一致）。前端是跨语言的第四份副本，
     * 无法共享常量，由 {@code .workbuddy/check-env.sh} 比对。</p>
     */
    public static final String DANMAKU_WS_PATH = "/ws/danmaku";

    /** 公开规则：{@code method == null} 表示不限方法；{@code antPattern} 是 Ant 风格路径 */
    public record PublicRule(String method, String antPattern) {
    }

    /**
     * 规则快照，供「白名单 ↔ Controller 映射」镜像测试使用（漂移点 P5）。
     *
     * <p>暴露清单本身而不是让测试自己抄一份：测试抄一份就又多了一处会漂移的副本，
     * 而且新加规则时镜像测试会自动覆盖，不用记得回来改。</p>
     */
    public static List<PublicRule> rules() {
        return RULES;
    }

    /**
     * 清单依据 {@code frontend/docs/api.md} 第 0.4 节白名单 + 仓储现状
     * （/api/user/check 是注册页的可用性校验，契约表漏列、两处现有配置均已放行，保持不变）。
     */
    private static final List<PublicRule> RULES = List.of(
            // 登录注册类：请求本身拿不到用户上下文
            new PublicRule(null, "/api/user/register"),
            new PublicRule(null, "/api/user/login"),
            new PublicRule(null, "/api/user/check"),
            // ⚠️ 不要把 /api/user/refresh 加回来（2026-10-29 已删除）：
            // 它只是 api.md 1.4 的「二期预留」，代码里从来没有实现过 ——
            // 白名单放行一个不存在的路径，等于让「匿名可访问」这条断言失去意义，
            // 而 PublicPathsMirrorTest 会立刻红。二期真做时再把实现与这条一起补。
            // 内部接口：给网关（或内部服务）用，调用方没有用户上下文
            new PublicRule(null, "/internal/**"),
            // 契约 1.9：个人主页内容列表。整条路径公开是因为「看别人」不要求登录，
            // 而「看自己」要求登录 —— 同一路径两种登录要求，网关白名单是路径级的、
            // 表达不了，所以整体放行、把登录判定下沉到业务（身份可选，见本类 Javadoc）
            new PublicRule("GET", "/api/user/contents"),
            // 只读公开：按 api.md 0.4 限定 GET
            new PublicRule("GET", "/api/user/users/*"),
            new PublicRule("GET", "/api/content/contents"),
            new PublicRule("GET", "/api/content/contents/*"),
            new PublicRule("GET", "/api/content/tags"),
            new PublicRule("GET", "/api/interaction/comments"),
            new PublicRule("GET", "/api/interaction/danmaku"),
            // Day35-D 增量拉取，与区间查询同为只读公开：Ant 匹配是整串匹配，
            // 上一条 "/api/interaction/danmaku" 不会覆盖 "/danmaku/since"。
            new PublicRule("GET", "/api/interaction/danmaku/since"),
            // 契约 3.8 弹幕 WebSocket：浏览器原生 WS 无法带自定义头，token 只能走 query，
            // 由 interaction-service 的握手拦截器自行校验（ADR-018 决策 A），
            // 网关不解析也不注入身份；方法不限是因为 SockJS 降级传输会用 POST。
            new PublicRule(null, DANMAKU_WS_PATH + "/**"));

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private PublicPaths() {
    }

    /**
     * 判定请求是否匿名可访问。
     *
     * <p>
     * 规则口径：
     * </p>
     * <ul>
     * <li><b>method 为 null</b>：任意方法都公开（登录注册、内部接口）。</li>
     * <li><b>method 限定 GET</b>：只读公开，写操作仍要求登录 ——
     * 服务内拦截器据此独立判定，绕过网关直连服务时 POST 依然进不来（纵深防御）。</li>
     * </ul>
     *
     * @param method HTTP 方法名（GET/POST/...），null 视为不限
     * @param uri    请求路径，会先做 cleanPath 规范化，防 /a/b/../c 穿越绕过
     */
    public static boolean isPublic(String method, String uri) {
        if (uri == null || uri.isEmpty()) {
            return false;
        }
        String cleaned = normalize(uri);
        for (PublicRule rule : RULES) {
            boolean methodMatch = rule.method() == null
                    || rule.method().equalsIgnoreCase(method);
            if (methodMatch && MATCHER.match(rule.antPattern(), cleaned)) {
                return true;
            }
        }
        return false;
    }

    /**
     * cleanPath 处理 ../ 与重复斜杠，但不去尾部斜杠 —— 而规则清单写的是无尾斜杠形态，
     * {@code /api/content/tags/} 与 {@code /api/content/tags} 必须判为同一路径，所以在这里收敛。
     */
    private static String normalize(String uri) {
        String cleaned = StringUtils.cleanPath(uri);
        return cleaned.length() > 1 && cleaned.endsWith("/")
                ? cleaned.substring(0, cleaned.length() - 1)
                : cleaned;
    }
}
