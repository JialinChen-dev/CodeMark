package com.codemark.gateway;

import com.codemark.common.auth.PublicPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关路由定义的断言：只验「1.9 那条特殊路由」的存在性与优先级。
 *
 * <h3>为什么值得为一段 yml 写测试</h3>
 * <p>契约 1.9 的路径是 {@code /api/user/contents}，语义却属内容域 ——
 * 契约的跨服务说明要求它由 <b>content-service</b> 承载（避免 user-service 依赖内容库）。
 * 但网关已有一条 {@code Path=/api/user/** → user-service} 的兜底路由，
 * Gateway 按优先级取第一条匹配：新路由一旦排到它后面，请求会被整个吃掉，
 * content-service 根本收不到，而外部表现只是 <b>404</b>。</p>
 *
 * <p>这是典型的静默失效：单测全绿、接口文档写着"已实现"、只有端到端点进去才是空的。
 * 更糟的是它不报错 —— 排查时你会先怀疑 Controller 映射、怀疑 Feign、怀疑数据库，
 * 最后才发现是 yml 里两行的先后顺序。所以在这里把它钉死。</p>
 *
 * <h3>为什么用显式 order 而不是「放在文件第一行」</h3>
 * <p>依赖定义顺序等于依赖一行注释和每个改这个文件的人的注意力。
 * 显式 {@code order: -1} 是<b>随路由走</b>的意图声明，
 * 有人把这段配置挪到文件末尾也不会失效。本测试断言 order 的大小关系，
 * 而不是断言它在 List 里的下标 —— 断言真正决定行为的那个量。</p>
 */
@SpringBootTest
class GatewayRouteOrderTest {

    @Autowired
    private RouteDefinitionLocator routeDefinitionLocator;

    @Test
    @DisplayName("1.9 路由指向 content-service，且优先级高于 /api/user/** 兜底路由")
    void userContentsRouteWinsOverUserServiceCatchAll() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        assertThat(routes).isNotNull();
        RouteDefinition mine = findById(routes, "user-contents").orElseThrow(
                () -> new AssertionError("缺少 id=user-contents 的路由"));
        RouteDefinition catchAll = findById(routes, "user-service").orElseThrow(
                () -> new AssertionError("缺少 id=user-service 的路由"));

        assertThat(mine.getUri().toString()).isEqualTo("lb://content-service");
        assertThat(mine.getPredicates()).extracting("name").contains("Path");
        assertThat(mine.getPredicates())
                .filteredOn(p -> "Path".equals(p.getName()))
                .extracting(p -> p.getArgs().values().toString())
                .first().asString().contains("/api/user/contents");

        assertThat(mine.getOrder()).as("优先级必须高于 /api/user/** 兜底路由，否则请求会被它整个吃掉")
                .isLessThan(catchAll.getOrder());
    }

    /**
     * Day34 限流的 route 级规则用 {@code content-service} 作为资源名。
     *
     * <p>资源名与 route id 是两处配置（规则在 Java、路由在 yml），漂移时规则不会报错，
     * 只是<b>永远不触发</b>。这条断言保证被限流的那条路由真的存在且路径规则覆盖
     * {@code /api/content/**}。</p>
     */
    @Test
    @DisplayName("Day34 限流目标：content-service 路由指向 content-service 且覆盖 /api/content/**")
    void contentServiceRouteIsTheRateLimitTarget() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        RouteDefinition route = findById(routes, "content-service").orElseThrow(
                () -> new AssertionError(
                        "缺少 id=content-service 的路由 —— 网关限流规则会永远不触发"));

        assertThat(route.getUri().toString()).isEqualTo("lb://content-service");
        assertThat(pathOf(route))
                .as("route 级限流按这个路径范围生效，改窄了会让详情页绕过限流")
                .contains("/api/content/**");
    }

    /**
     * Day34 只加 Sentinel，不许改路由表。
     *
     * <p>限流链路依赖「路由先匹配、再进 GlobalFilter 链」这个顺序；
     * 路由被误删/改名时，规则不会报错，只会因为 route id 对不上而永不触发。
     * 这里用 {@code contains} 而不是 {@code containsExactly}：允许以后加新路由，
     * 但既有 8 条一条都不能少。</p>
     */
    @Test
    @DisplayName("Day34 路由表基线：既有 8 条 route id 一条都不能少")
    void allExistingRouteIdsRemain() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        assertThat(routes)
                .extracting(RouteDefinition::getId)
                .contains(
                        "user-contents",
                        "user-service",
                        "content-service",
                        "interaction-service",
                        "interaction-ws",
                        "admin-content",
                        "admin-user",
                        "admin-service");
    }

    private static Optional<RouteDefinition> findById(List<RouteDefinition> routes, String id) {
        return routes.stream().filter(r -> id.equals(r.getId())).findFirst();
    }

    // ==================================================================
    // Day26：/api/admin/** 被整段指向 user-service，导致审核列表 404
    // ==================================================================

    /**
     * 🔴 后台三个管理模块不是同一个服务承载的：
     * 4.1/4.2 内容审核在 <b>content-service</b>，4.3/4.4 用户管理在 <b>user-service</b>。
     *
     * <p>Day26 的症状极具误导性：用户列表 200（有数据），审核列表 404「接口不存在」。
     * 看着像「前端没接」或「后端没实现」，实际只是那条
     * {@code Path=/api/admin/**} 把两个服务混成了一条 ——
     * 审核请求被送去 user-service，那边没有这个 Controller，于是 404。</p>
     *
     * <p>⚠️ 与本类上面的 1.9 是<b>同一个坑</b>：都是「兜底路由吃掉了更具体的路由」。
     * 差别只在这次是 Path 前缀不够具体，所以必须拆成两条。</p>
     */
    @Test
    @DisplayName("🔴 /api/admin/contents/** 路由到 content-service（审核列表不在 user-service 上）")
    void adminContentsRouteTargetsContentService() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        RouteDefinition adminContents = findById(routes, "admin-content").orElseThrow(
                () -> new AssertionError(
                        "缺少 id=admin-content 的路由 —— 审核列表会被送进 user-service，"
                                + "表现为 404「接口不存在」"));

        assertThat(adminContents.getUri().toString())
                .as("4.1/4.2 内容审核由 content-service 承载（契约 2.x 同域）")
                .isEqualTo("lb://content-service");
        assertThat(pathOf(adminContents))
                .as("Path 必须是 /api/admin/contents/**，写窄了才会被下面的兜底吃掉")
                .contains("/api/admin/contents");
    }

    @Test
    @DisplayName("🔴 /api/admin/users/** 路由到 user-service")
    void adminUsersRouteTargetsUserService() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        RouteDefinition adminUsers = findById(routes, "admin-user").orElseThrow(
                () -> new AssertionError("缺少 id=admin-user 的路由"));

        assertThat(adminUsers.getUri().toString()).isEqualTo("lb://user-service");
        assertThat(pathOf(adminUsers)).contains("/api/admin/users");
    }

    @Test
    @DisplayName("🔴 两条具体路由的优先级都必须高于 /api/admin/** 兜底")
    void specificAdminRoutesWinOverCatchAll() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        RouteDefinition catchAll = findById(routes, "admin-service").orElseThrow(
                () -> new AssertionError("缺少 id=admin-service 的兜底路由"));

        for (String id : List.of("admin-content", "admin-user")) {
            RouteDefinition specific = findById(routes, id).orElseThrow();
            assertThat(specific.getOrder())
                    .as(id + " 的优先级必须高于 /api/admin/** 兜底，"
                            + "否则请求会被整段吃掉（症状是 404 而不是 500）")
                    .isLessThan(catchAll.getOrder());
        }
    }

    /**
     * 契约 3.8 的 WebSocket 路由。
     *
     * <p>🔴 必须用 {@code lb:ws://} 而不是 {@code lb://}：后者按普通 HTTP 转发，
     * 不处理 Upgrade 握手，浏览器侧表现为连接立刻失败或退化成 SockJS 轮询。
     * 而路径也必须覆盖 SockJS 的子路径（原生 WS 是 {@code /websocket}，
     * 降级传输是 {@code /info}、{@code /xhr_streaming}）。</p>
     */
    @Test
    @DisplayName("契约 3.8：/ws/danmaku/** 以 ws 协议转发到 interaction-service")
    void danmakuWebSocketRouteTargetsInteractionService() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        RouteDefinition ws = findById(routes, "interaction-ws").orElseThrow(
                () -> new AssertionError("缺少 id=interaction-ws 的路由 —— 弹幕握手会停在网关"));

        assertThat(ws.getUri().toString())
                .as("ws:// 才会透传 Upgrade 头")
                .isEqualTo("lb:ws://interaction-service");
        // 漂移点 P4：前缀引用常量而不是字面量 —— yml 引不到 Java 常量，
        // 这条断言就是「yml 与 PublicPaths.DANMAKU_WS_PATH 一致」的守卫（改端点漏同步会立刻红）。
        assertThat(pathOf(ws))
                .as("路径必须与 PublicPaths.DANMAKU_WS_PATH 一致，且覆盖 SockJS 的子路径")
                .contains(PublicPaths.DANMAKU_WS_PATH + "/**");
    }

    private static String pathOf(RouteDefinition route) {
        return route.getPredicates()
                .stream()
                .filter(p -> "Path".equals(p.getName()))
                .map(p -> p.getArgs().values().toString())
                .findFirst()
                .orElse("");
    }
}
