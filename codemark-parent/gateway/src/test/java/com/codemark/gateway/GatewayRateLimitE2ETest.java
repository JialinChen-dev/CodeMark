package com.codemark.gateway;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.DefaultBlockRequestHandler;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.alibaba.csp.sentinel.adapter.spring.webflux.SentinelWebFluxFilter;
import com.codemark.gateway.config.SentinelFlowProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关限流端到端测试（Day34 T5 的意图：用真实 HTTP 证伪「静默失效」）。
 *
 * <p>前面的测试都是「容器里有 Bean / 规则表里有数据」，它们证明不了请求真的会被挡住。
 * 这里起一个真实的 Netty 端口，走完整条网关过滤链：
 * <b>路由匹配 → 鉴权 -100 → 限流 -90 → 路由转发</b>。</p>
 *
 * <p><b>规则由测试自己装</b>，而不是依赖 T4 的配置装载：本类的职责是验证
 * 「超限 → 429/9001 + Retry-After」和「401 不会被 429 抢走」；
 * 配置默认值与正则命中由 {@link com.codemark.gateway.config.GatewayFlowRuleTest} 负责。
 * 这样两者失败时能立刻区分是「规则没装」还是「响应/顺序错了」。</p>
 *
 * <p>不依赖 Nacos/MySQL/真实下游：下游找不到实例时网关返回 503，这是允许的边界；
 * 本类只硬断言 429 子集与 401 顺序。测试结束后把规则表恢复原样，避免污染同 JVM 的其他用例。</p>
 *
 * <p>⚠️ 红灯阶段会先在 {@link #assertCustomBlockHandlerRegistered()} 失败：SCA 默认
 * {@code DefaultBlockRequestHandler} 链接 Spring 5 的 {@code ServerResponse.status(HttpStatus)}，
 * 在 Spring 6.1 上必抛 {@code NoSuchMethodError}，429 会退化成「连接被提前关闭」。
 * 这正好说明 T2 的自定义 Handler 不是可选项。</p>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.cloud.nacos.discovery.enabled=false",
                "spring.cloud.nacos.discovery.register-enabled=false",
                "spring.cloud.service-registry.auto-registration.enabled=false"
        })
class GatewayRateLimitE2ETest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ROUTE_ID = "content-service";
    private static final String DETAIL_PATH = "/api/content/contents/1";
    private static final String PUBLISH_PATH = "/api/content/contents";

    @LocalServerPort
    private int port;

    @Autowired
    private ApplicationContext ctx;

    @Autowired
    private SentinelFlowProperties properties;

    private WebClient client;
    private Set<GatewayFlowRule> originalRules;

    @BeforeEach
    void setUp() {
        client = WebClient.builder()
                .baseUrl("http://localhost:" + port)
                .build();
        // 快照：测试结束后 loadRules 恢复，避免把低阈值泄漏给其他测试类
        originalRules = new HashSet<>(GatewayRuleManager.getRules());
    }

    @AfterEach
    void restoreRules() {
        GatewayRuleManager.loadRules(originalRules);
    }

    @Test
    @DisplayName("通用 WebFlux 过滤器必须关闭：属性为 false，且容器里没有 SentinelWebFluxFilter")
    void genericWebFluxFilterIsDisabled() {
        // 不是靠 yml 才关的：spring-cloud-alibaba-sentinel-gateway 自带
        // GatewayEnvironmentPostProcessor，它在 defaultProperties 里把该属性设成 false。
        // 这里同时钉属性和 Bean 存在性：有人显式改成 true 时会立刻红。
        assertThat(ctx.getEnvironment().getProperty("spring.cloud.sentinel.filter.enabled", Boolean.class))
                .as("网关会同时跑 SentinelGatewayFilter 与 SentinelWebFluxFilter 两套判定，"
                        + "每请求两次 entry；显式开启时必须知道自己在做什么")
                .isFalse();
        assertThat(ctx.getBeanNamesForType(SentinelWebFluxFilter.class))
                .as("网关是 REACTIVE 应用，starter 默认还会注册 SentinelWebFluxFilter（@Order(-1)）")
                .isEmpty();
    }

    @Test
    @DisplayName("连续请求必然出现 429，且 body 是 9001 契约、带 Retry-After")
    void overLimitRequestReturns429Contract() throws Exception {
        assertCustomBlockHandlerRegistered();
        // count=0：动作上等价于「全部拒绝」，只为让 429 立刻出现，不依赖窗口边界与请求耗时。
        // 真实阈值语义由 GatewayFlowRuleTest 覆盖。
        limitContentRoute(0, 1);

        ClientResponse limited = null;
        String limitedBody = null;
        for (int attempt = 0; attempt < 10 && limited == null; attempt++) {
            ClientResponse response = client.get().uri(DETAIL_PATH).exchange()
                    .block(Duration.ofSeconds(5));
            String body = response.bodyToMono(String.class).block(Duration.ofSeconds(2));
            if (response.statusCode().value() == HttpStatus.TOO_MANY_REQUESTS.value()) {
                limited = response;
                limitedBody = body;
            }
        }

        assertThat(limited)
                .as("连续请求没有出现 429：Sentinel 过滤器没进链路，或规则没生效（T1/T3/T4 未完成）")
                .isNotNull();
        assertThat(limited.headers().asHttpHeaders().getFirst("Retry-After"))
                .as("429 必须带 Retry-After，且与 interval-sec 同源")
                .isEqualTo(String.valueOf(properties.getIntervalSec()));

        JsonNode json = MAPPER.readTree(limitedBody);
        assertThat(json.get("code").asInt()).isEqualTo(9001);
        assertThat(json.get("msg").asText()).isEqualTo("网关限流");
        assertThat(json.get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("未登录发布仍是 401：鉴权必须先于限流，不能把 401 变成 429")
    void unauthenticatedPublishStays401() {
        assertCustomBlockHandlerRegistered();
        // count=0 + 5 秒窗口：把配额确定地用光，排除窗口边界造成的假绿
        limitContentRoute(0, 5);
        for (int i = 0; i < 5; i++) {
            client.get().uri(DETAIL_PATH).exchange().block(Duration.ofSeconds(5))
                    .bodyToMono(String.class).block(Duration.ofSeconds(2));
        }

        ClientResponse response = client.post().uri(PUBLISH_PATH).exchange()
                .block(Duration.ofSeconds(5));
        String body = response.bodyToMono(String.class).block(Duration.ofSeconds(2));

        assertThat(response.statusCode().value())
                .as("限流若排在鉴权之前（order=-101 或 SCA 默认 Integer.MIN_VALUE），这里会是 429")
                .isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(body).contains("\"code\":401");
    }

    @Test
    @DisplayName("公开详情不会被限流改成「需要登录」")
    void publicDetailIsStillAnonymous() {
        // 不装规则：这一条是「限流不改变公开路径语义」的回归测试，现在就应该是绿的
        ClientResponse response = client.get().uri(DETAIL_PATH).exchange()
                .block(Duration.ofSeconds(5));
        int status = response.statusCode().value();
        response.bodyToMono(String.class).block(Duration.ofSeconds(2));

        assertThat(status)
                .as("GET 详情在 PublicPaths 里是公开的：允许 503（下游未启动），但绝不能变成 401/403")
                .isNotIn(HttpStatus.UNAUTHORIZED.value(), HttpStatus.FORBIDDEN.value());
    }

    // ==================== 辅助 ====================

    private void assertCustomBlockHandlerRegistered() {
        assertThat(GatewayCallbackManager.getBlockHandler())
                .as("仍是 SCA 默认 DefaultBlockRequestHandler：它链接 Spring 5 的 "
                        + "ServerResponse.status(HttpStatus)，在 Spring 6.1 上会 NoSuchMethodError，"
                        + "429 会退化成连接中断（T2 未落地）")
                .isNotInstanceOf(DefaultBlockRequestHandler.class);
    }

    private void limitContentRoute(int count, long intervalSec) {
        GatewayFlowRule rule = new GatewayFlowRule(ROUTE_ID)
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID)
                .setCount(count)
                .setIntervalSec(intervalSec)
                .setBurst(0);
        GatewayRuleManager.loadRules(Set.of(rule));
    }
}
