package com.codemark.interaction.config;

import com.codemark.common.auth.PublicPaths;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 漂移点 P5：{@code PublicPaths}（白名单）↔ Controller 映射的镜像契约（interaction-service 侧）。
 *
 * <p>只验本服务承载的 REST 路径。{@code /ws/danmaku/**} 是 STOMP 端点、不是 Controller 映射，
 * 所以它不在本测试范围 —— 它的三处一致性由 {@code PublicPaths.DANMAKU_WS_PATH} 与
 * {@code GatewayRouteOrderTest} 负责。</p>
 */
@SpringBootTest
class PublicPathsMirrorTest {

    /** 本服务承载的路径前缀 */
    private static final List<String> OWNED = List.of("/api/interaction/", "/internal/");

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    @Qualifier("requestMappingHandlerMapping")
    @Autowired
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    @DisplayName("P5：白名单里属于 interaction-service 的每条公开路径，都必须有 Controller 真的映射它")
    void everyOwnedPublicRuleHasRealMapping() {
        Set<String> mappings = handlerMapping.getHandlerMethods().keySet().stream()
                .map(RequestMappingInfo::getPathPatternsCondition)
                .filter(Objects::nonNull)
                .flatMap(condition -> condition.getPatternValues().stream())
                .map(path -> path.replaceAll("\\{[^}]*}", "*"))
                .collect(Collectors.toSet());

        List<PublicPaths.PublicRule> owned = PublicPaths.rules().stream()
                .filter(rule -> OWNED.stream().anyMatch(rule.antPattern()::startsWith))
                .toList();

        assertThat(owned)
                .as("一条属于本服务的规则都没匹配到 —— OWNED 前缀写错了，这条测试等于空转")
                .isNotEmpty();

        for (PublicPaths.PublicRule rule : owned) {
            assertThat(mappings.stream().anyMatch(path -> MATCHER.match(rule.antPattern(), path)))
                    .as("PublicPaths 放行了 %s，但 interaction-service 没有任何 Controller 映射它 ——"
                            + " 白名单写着「已支持」，实际匿名访问拿到的是 404", rule.antPattern())
                    .isTrue();
        }
    }
}
