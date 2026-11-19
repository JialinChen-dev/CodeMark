package com.codemark.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiDefinition;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPathPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.GatewayApiDefinitionManager;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关规则装载测试（Day34 T4 的验收点）。
 *
 * <p>规则「装了」和「生效」是两件事。Sentinel 的 {@code getRules()} 返回的是内存副本，
 * 用 {@code getRules().add(...)} 再回写不会生效；必须走 {@code loadRules(...)} 覆盖式装载。
 * 这个类直接读 Sentinel 的规则注册表，验证的是<b>真进了进程</b>，而不是「代码里写了 setCount」。</p>
 *
 * <p>断言分成三层：</p>
 * <ol>
 * <li><b>条数与资源名</b>：2 条，分别是 route 级 {@code content-service} 与 API 分组级
 * {@code api.content.detail}。资源名对不上时，规则不会报错，只是永远不触发。</li>
 * <li><b>阈值语义</b>：规则里的 count / interval / burst 必须与
 * {@link SentinelFlowProperties}（{@code codemark.sentinel.flow.*}）一致；
 * QPS 档、快速失败、不排队。断言不写死数字，Day35 压测后只改配置。</li>
 * <li><b>分组正则</b>：只命中 {@code /api/content/contents/{数字id}}，不能命中
 * {@code /search}、列表、发布、评论子路径。用 EXACT/PREFIX 配 {@code *} 是最隐蔽的写法 ——
 * 分组规则永不命中且不报错。</li>
 * </ol>
 */
@SpringBootTest
class GatewayFlowRuleTest {

    /** route id，必须与 application.yml 里那条 {@code Path=/api/content/**} 一致。 */
    private static final String ROUTE_ID = "content-service";

    /** API 分组名，与分组规则的 resource 必须完全相同。 */
    private static final String API_NAME = "api.content.detail";

    @Autowired
    private RouteDefinitionLocator routeDefinitionLocator;

    @Autowired
    private SentinelFlowProperties properties;

    @Test
    @DisplayName("启动后恰有 2 条网关规则：route 级 content-service + API 分组级 api.content.detail")
    void exactlyTwoGatewayRules() {
        Set<GatewayFlowRule> rules = GatewayRuleManager.getRules();

        assertThat(rules)
                .as("getRules 为空说明规则没进进程；此时请求永远不会被限流，且没有任何报错")
                .hasSize(2);
        assertThat(rules)
                .extracting(GatewayFlowRule::getResource)
                .containsExactlyInAnyOrder(ROUTE_ID, API_NAME);
    }

    @Test
    @DisplayName("route 级规则：资源名是存在的 route id、QPS 档、400/s、窗口 1s、不排队")
    void routeRuleContract() {
        GatewayFlowRule rule = rule(ROUTE_ID);

        assertThat(rule.getResourceMode())
                .as("route 级规则必须按 route id 匹配")
                .isEqualTo(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID);
        assertThat(rule.getGrade())
                .as("按 QPS 而不是线程数限流")
                .isEqualTo(RuleConstant.FLOW_GRADE_QPS);
        assertThat(rule.getCount())
                .as("阈值必须来自 codemark.sentinel.flow 配置（Day35 压测后只改配置，不改代码）")
                .isEqualTo(properties.getRouteCount());
        assertThat(rule.getIntervalSec())
                .as("滑动窗口统计周期；Retry-After 从同一份配置读取")
                .isEqualTo(properties.getIntervalSec());
        assertThat(rule.getBurst())
                .as("route 级不加突发额度，超了就是超了")
                .isZero();
        assertThat(rule.getControlBehavior())
                .as("快速失败，不做匀速排队：排队会占住 Netty event loop")
                .isEqualTo(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
        // maxQueueingTimeoutMs 只在 CONTROL_BEHAVIOR_RATE_LIMITER（匀速排队）下参与判定；
        // 上面已断言 CONTROL_BEHAVIOR_DEFAULT，它的默认值（500）不参与任何行为，不做数值断言。
    }

    @Test
    @DisplayName("route 级规则的资源名必须是真实存在的 route id（否则规则永不触发）")
    void routeRuleResourceIsAnExistingRouteId() {
        List<RouteDefinition> routes = routeDefinitionLocator.getRouteDefinitions()
                .collectList().block();

        assertThat(routes)
                .as("规则资源名与路由 id 漂移时，规则看起来装了，实际一条都不命中")
                .extracting(RouteDefinition::getId)
                .contains(ROUTE_ID);
    }

    @Test
    @DisplayName("API 分组规则：自定义 API 名、80/s + burst 20、窗口 1s")
    void apiGroupRuleContract() {
        GatewayFlowRule rule = rule(API_NAME);

        assertThat(rule.getResourceMode())
                .as("分组规则必须按自定义 API 名匹配，不能按 route id")
                .isEqualTo(SentinelGatewayConstants.RESOURCE_MODE_CUSTOM_API_NAME);
        assertThat(rule.getGrade()).isEqualTo(RuleConstant.FLOW_GRADE_QPS);
        assertThat(rule.getCount()).isEqualTo(properties.getDetailCount());
        assertThat(rule.getIntervalSec()).isEqualTo(properties.getIntervalSec());
        assertThat(rule.getBurst())
                .as("详情页允许窗口内突发，额度同样来自配置，避免正常用户刷新被误伤")
                .isEqualTo(properties.getDetailBurst());
    }

    @Test
    @DisplayName("分组定义必须用 REGEX，且只命中 /api/content/contents/{数字id}")
    void apiDefinitionMatchesDetailPathOnly() {
        ApiDefinition definition = GatewayApiDefinitionManager.getApiDefinition(API_NAME);

        assertThat(definition)
                .as("分组名必须与规则 resource 完全一致，否则两套名字永不重合")
                .isNotNull();
        assertThat(definition.getPredicateItems()).hasSize(1);

        ApiPredicateItem item = definition.getPredicateItems().iterator().next();
        assertThat(item).isInstanceOf(ApiPathPredicateItem.class);

        ApiPathPredicateItem pathItem = (ApiPathPredicateItem) item;
        assertThat(pathItem.getMatchStrategy())
                .as("必须用 REGEX；EXACT/PREFIX 配 * 会让分组规则永不命中且不报错")
                .isEqualTo(SentinelGatewayConstants.URL_MATCH_STRATEGY_REGEX);

        String regex = pathItem.getPattern();
        assertThat(regex).as("分组必须配置路径正则").isNotBlank();

        // 命中：详情页（纯数字 id）
        assertMatches(regex, "/api/content/contents/1", true);
        assertMatches(regex, "/api/content/contents/9527", true);

        // 不命中：搜索、列表、发布、评论子路径、其他域的同类路径
        assertMatches(regex, "/api/content/contents/search", false);
        assertMatches(regex, "/api/content/contents", false);
        assertMatches(regex, "/api/content/contents/1/comments", false);
        assertMatches(regex, "/api/user/contents", false);
    }

    // ==================== 辅助 ====================

    private static GatewayFlowRule rule(String resource) {
        return GatewayRuleManager.getRules().stream()
                .filter(rule -> resource.equals(rule.getResource()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "缺少资源名为 " + resource + " 的网关规则（T4 未装载，或资源名漂移）"));
    }

    /**
     * 用与 Sentinel 相同的语义（{@code String.matches} / {@code Pattern.matches}，整段匹配）验证正则。
     * 不是「照着实现写一遍」：期望值来自契约里对「详情路径」的定义，实现换成正则写法也会通过。
     */
    private static void assertMatches(String regex, String path, boolean expected) {
        assertThat(Pattern.compile(regex).matcher(path).matches())
                .as("分组正则 [%s] 对路径 [%s] 的匹配结果", regex, path)
                .isEqualTo(expected);
    }
}
