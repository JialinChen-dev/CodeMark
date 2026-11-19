package com.codemark.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiDefinition;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPathPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.GatewayApiDefinitionManager;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 网关规则装载（Day34 T4）。
 *
 * <p>两层规则：</p>
 * <ol>
 * <li><b>route 级</b>：资源名就是 route id {@code content-service}，
 * 保护整条 {@code /api/content/**}；</li>
 * <li><b>API 分组级</b>：{@code api.content.detail} + REGEX，
 * 只命中详情页 {@code /api/content/contents/{数字id}}，不影响搜索、列表、发布。</li>
 * </ol>
 *
 * <p>必须用 {@link GatewayRuleManager#loadRules} 覆盖式装载：
 * {@code getRules()} 返回的是副本，{@code getRules().add(...)} 再回写不会生效，
 * 且失败时完全静默。</p>
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(SentinelFlowProperties.class)
public class GatewayFlowRuleConfig {

    /** 与 application.yml 的 route id 一致；漂移时规则不会报错，只会永不触发 */
    static final String CONTENT_ROUTE_ID = "content-service";

    /** 分组名必须与规则 resource 完全相同 */
    static final String CONTENT_DETAIL_API = "api.content.detail";

    /** 只命中纯数字 id 的详情页，不命中 /search、列表、发布与评论子路径 */
    static final String CONTENT_DETAIL_PATTERN = "/api/content/contents/\\d+";

    /** 静态初始化即校验正则：非法正则在启动阶段就失败，而不是装了条永不命中的规则 */
    private static final Pattern DETAIL_PATH_REGEX = Pattern.compile(CONTENT_DETAIL_PATTERN);

    /** 第一阶段规则是代码默认值，条数固定为 2 */
    private static final int EXPECTED_RULE_COUNT = 2;

    private final SentinelFlowProperties properties;

    public GatewayFlowRuleConfig(SentinelFlowProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void loadRules() {
        defineDetailApi();
        GatewayRuleManager.loadRules(Set.of(buildRouteRule(), buildDetailRule()));
        verifyLoaded();
        logLoaded();
    }

    private void defineDetailApi() {
        ApiDefinition detailApi = new ApiDefinition(CONTENT_DETAIL_API)
                .setPredicateItems(Set.<ApiPredicateItem>of(new ApiPathPredicateItem()
                        .setPattern(DETAIL_PATH_REGEX.pattern())
                        .setMatchStrategy(SentinelGatewayConstants.URL_MATCH_STRATEGY_REGEX)));
        GatewayApiDefinitionManager.loadApiDefinitions(Set.of(detailApi));
    }

    private GatewayFlowRule buildRouteRule() {
        return new GatewayFlowRule(CONTENT_ROUTE_ID)
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID)
                .setGrade(RuleConstant.FLOW_GRADE_QPS)
                .setCount(properties.getRouteCount())
                .setIntervalSec(properties.getIntervalSec())
                .setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT)
                .setBurst(0);
    }

    private GatewayFlowRule buildDetailRule() {
        return new GatewayFlowRule(CONTENT_DETAIL_API)
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_CUSTOM_API_NAME)
                .setGrade(RuleConstant.FLOW_GRADE_QPS)
                .setCount(properties.getDetailCount())
                .setIntervalSec(properties.getIntervalSec())
                .setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT)
                .setBurst(properties.getDetailBurst());
    }

    /**
     * 第一阶段规则是代码默认值，不允许静默空或静默少一条：
     * 装完立刻回读，条数或资源名对不上直接失败启动。
     * 否则会出现「启动正常、接口全通、限流从未生效」这种最难排查的状态。
     */
    private void verifyLoaded() {
        Set<GatewayFlowRule> loaded = GatewayRuleManager.getRules();
        boolean routePresent = loaded.stream()
                .anyMatch(rule -> CONTENT_ROUTE_ID.equals(rule.getResource()));
        boolean detailPresent = loaded.stream()
                .anyMatch(rule -> CONTENT_DETAIL_API.equals(rule.getResource()));
        if (loaded.size() != EXPECTED_RULE_COUNT || !routePresent || !detailPresent) {
            throw new IllegalStateException("Sentinel 网关规则装载失败，期望 " + EXPECTED_RULE_COUNT
                    + " 条（" + CONTENT_ROUTE_ID + " / " + CONTENT_DETAIL_API + "），实际 " + loaded);
        }
    }

    private void logLoaded() {
        log.info("Sentinel 网关规则已装载：route={}({}/{}s, burst=0), api={}({}/{}s, burst={})",
                CONTENT_ROUTE_ID, properties.getRouteCount(), properties.getIntervalSec(),
                CONTENT_DETAIL_API, properties.getDetailCount(), properties.getIntervalSec(),
                properties.getDetailBurst());
    }
}
