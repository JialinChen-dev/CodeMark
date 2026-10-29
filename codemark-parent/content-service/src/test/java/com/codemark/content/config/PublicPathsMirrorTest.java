package com.codemark.content.config;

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
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 漂移点 P5：{@code PublicPaths}（白名单）↔ Controller 映射的镜像契约。
 *
 * <p>以前这两处互不相认：改了一条 REST 路径而漏改白名单 →
 * 原本公开的 GET 突然变 401；反过来漏删白名单 →
 * 已经不存在的路径仍然匿名放行。两种都不会有任何报错。</p>
 *
 * <p>这里只验<b>本服务承载的那部分</b>：从 {@code PublicPaths.rules()} 取出属于本服务
 * 命名空间的规则，逐条要求 {@link RequestMappingHandlerMapping} 里真的有映射能匹配它。
 * 清单本身不在这里抄一份 —— 抄一份就又制造了一处会漂移的副本。</p>
 *
 * <p>⚠️ 不验的方向：Controller 新增了路径但白名单没加。那需要知道「哪些接口本该公开」，
 * 代码里没有这个信息，只能靠 api.md 评审。</p>
 */
@SpringBootTest
class PublicPathsMirrorTest {

    /** 本服务承载的路径前缀（含契约 1.9 里「路径在用户域、语义属内容域」的那条） */
    private static final List<String> OWNED = List.of(
            "/api/content/",
            "/api/user/contents",
            "/internal/");

    /** 路径前缀虽在上面的范围里，但由别的服务承载，不在本服务的镜像范围 */
    private static final List<String> NOT_OWNED = List.of();

    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    @Qualifier("requestMappingHandlerMapping")
    @Autowired
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    @DisplayName("P5：白名单里属于 content-service 的每条公开路径，都必须有 Controller 真的映射它")
    void everyOwnedPublicRuleHasRealMapping() {
        Set<String> mappings = handlerMapping.getHandlerMethods().keySet().stream()
                .map(RequestMappingInfo::getPathPatternsCondition)
                .filter(java.util.Objects::nonNull)
                .flatMap(condition -> condition.getPatternValues().stream())
                // {contentId} / {*path} 都归一成 *，才能和 Ant 风格的白名单规则比对
                .map(PublicPathsMirrorTest::toAntPattern)
                .collect(Collectors.toSet());

        List<PublicPaths.PublicRule> owned = PublicPaths.rules().stream()
                .filter(rule -> OWNED.stream().anyMatch(rule.antPattern()::startsWith))
                .filter(rule -> NOT_OWNED.stream().noneMatch(rule.antPattern()::startsWith))
                .toList();

        assertThat(owned)
                .as("一条属于本服务的规则都没匹配到 —— OWNED 前缀写错了，这条测试等于空转")
                .isNotEmpty();

        for (PublicPaths.PublicRule rule : owned) {
            assertThat(mappings.stream().anyMatch(path -> MATCHER.match(rule.antPattern(), path)))
                    .as("PublicPaths 放行了 %s，但 content-service 没有任何 Controller 映射它 ——"
                            + " 白名单写着「已支持」，实际匿名访问拿到的是 404", rule.antPattern())
                    .isTrue();
        }
    }

    private static String toAntPattern(String pathPattern) {
        return pathPattern.replaceAll("\\{[^}]*}", "*");
    }
}
