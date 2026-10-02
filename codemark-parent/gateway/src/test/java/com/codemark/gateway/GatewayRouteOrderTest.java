package com.codemark.gateway;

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

    private static Optional<RouteDefinition> findById(List<RouteDefinition> routes, String id) {
        return routes.stream().filter(r -> id.equals(r.getId())).findFirst();
    }
}
