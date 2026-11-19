package com.codemark.gateway.filter;

import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.BlockRequestHandler;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.DefaultBlockRequestHandler;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.exception.SentinelGatewayBlockExceptionHandler;
import com.alibaba.csp.sentinel.slots.block.authority.AuthorityException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeException;
import com.alibaba.csp.sentinel.slots.block.flow.FlowException;
import com.alibaba.csp.sentinel.slots.block.flow.param.ParamFlowException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.gateway.config.SentinelFlowProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 网关降级响应契约测试（Day34 T2 的验收点）。
 *
 * <p><b>测试 Seam</b>：不是直接 new 一个 Handler，而是把 {@code BlockException} 交给容器里
 * 注册的 {@link SentinelGatewayBlockExceptionHandler}，再看最终写出的 HTTP 响应。
 * 这条路径覆盖了三件容易各错一半的事：</p>
 * <ol>
 * <li>自定义 {@code BlockRequestHandler} 真的被 SCA 的 {@code @PostConstruct} 注册进
 * {@link GatewayCallbackManager}（Bean 存在 ≠ 被使用）；</li>
 * <li>四种 {@code BlockException} 子类的映射：Flow/ParamFlow→429/9001、Degrade→503/9002、
 * Authority→403/4003。⚠️ 网关规则会被 Sentinel 转成参数流控规则，
 * <b>真实网关限流抛出的是 {@link ParamFlowException}</b>，不是服务层的 {@link FlowException}；
 * 只认 Flow 的 Handler 在真机上会漏掉所有网关限流；</li>
 * <li>响应体是项目统一的 {@code Result} 信封（{@code code/msg/data}）且带 {@code Retry-After}。</li>
 * </ol>
 *
 * <p>红灯原因（T2 未落地时）：SCA 默认 {@code DefaultBlockRequestHandler} 无论哪种异常都返回
 * 429，body 是 {@code {"code":429,"message":"Blocked by Sentinel: ..."}}，没有 Retry-After。</p>
 */
@SpringBootTest
class GatewayBlockHandlerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private SentinelFlowProperties properties;

    @Autowired(required = false)
    private SentinelGatewayBlockExceptionHandler exceptionHandler;

    @Test
    @DisplayName("FlowException → 429 / code=9001 / msg=网关限流 / data=null / Retry-After=1")
    void flowExceptionReturnsUnified429() throws Exception {
        MockServerWebExchange exchange = exchange("/api/content/contents/1");

        blocked(exchange, new FlowException("sentinel-flow"));

        assertGatewayRateLimitedResponse(exchange);
    }

    /**
     * 🔴 网关限流的<b>真实</b>异常路径。
     *
     * <p>{@code GatewayRuleManager} 会把 {@code GatewayFlowRule} 转成参数流控规则，
     * {@code SentinelGatewayFilter} 命中阈值时抛的是 {@link ParamFlowException}
     * （实测日志：{@code ParamFlowException: $D}），不是 {@link FlowException}。
     * 只按 Flow 分流的 Handler 在单测里可能全绿，真机上却<b>一条限流都拦不住</b>。</p>
     */
    @Test
    @DisplayName("ParamFlowException（网关规则的真实异常）→ 429 / 9001 / Retry-After=1")
    void paramFlowExceptionReturnsUnified429() throws Exception {
        MockServerWebExchange exchange = exchange("/api/content/contents/1");

        blocked(exchange, new ParamFlowException("content-service", "1"));

        assertGatewayRateLimitedResponse(exchange);
    }

    @Test
    @DisplayName("DegradeException → 503 / code=9002 / msg=下游服务不可用")
    void degradeExceptionReturns503() throws Exception {
        MockServerWebExchange exchange = exchange("/api/content/contents/1");

        blocked(exchange, new DegradeException("sentinel-degrade"));

        assertThat(exchange.getResponse().getStatusCode())
                .as("熔断/降级是「现在服务不可用」，不是「你请求太快」，状态码必须区分")
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        JsonNode body = MAPPER.readTree(exchange.getResponse().getBodyAsString().block());
        assertThat(body.get("code").asInt()).isEqualTo(ErrorCode.DOWNSTREAM_UNAVAILABLE.getCode());
        assertThat(body.get("msg").asText()).isEqualTo(ErrorCode.DOWNSTREAM_UNAVAILABLE.getMessage());
        assertThat(body.get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("AuthorityException → 403 / code=4003 / msg=该操作不被允许")
    void authorityExceptionReturns403() throws Exception {
        MockServerWebExchange exchange = exchange("/api/content/contents/1");

        blocked(exchange, new AuthorityException("sentinel-authority"));

        assertThat(exchange.getResponse().getStatusCode())
                .as("授权规则拦截属于 403，不能复用 429")
                .isEqualTo(HttpStatus.FORBIDDEN);

        JsonNode body = MAPPER.readTree(exchange.getResponse().getBodyAsString().block());
        assertThat(body.get("code").asInt()).isEqualTo(ErrorCode.FORBIDDEN.getCode());
        assertThat(body.get("msg").asText()).isEqualTo(ErrorCode.FORBIDDEN.getMessage());
        assertThat(body.get("data").isNull()).isTrue();
    }

    @Test
    @DisplayName("响应已提交时不再写：不能抛 'response already committed'")
    void committedResponseIsNotWrittenAgain() {
        MockServerWebExchange exchange = exchange("/api/content/contents/1");
        // 先把响应标记成已提交，模拟「下游已经写了一半」的场景
        exchange.getResponse().setComplete().block(Duration.ofSeconds(5));

        BlockRequestHandler handler = customBlockHandler();

        assertThatCode(() -> handler.handleRequest(exchange, new FlowException("sentinel-flow"))
                .block(Duration.ofSeconds(5)))
                .as("已提交还继续写会抛 IllegalStateException，客户端拿到的是连接中断而不是 429")
                .doesNotThrowAnyException();
        assertThat(handler.handleRequest(exchange, new FlowException("sentinel-flow"))
                        .block(Duration.ofSeconds(5)))
                .as("已提交时 Handler 必须返回空 Mono，交给上层直接结束")
                .isNull();
    }

    // ==================== 辅助 ====================

    /** 9001 契约的所有可观察点：状态码、Retry-After、Content-Type、Result 信封。 */
    private void assertGatewayRateLimitedResponse(MockServerWebExchange exchange) throws Exception {
        assertThat(exchange.getResponse().getStatusCode())
                .as("限流必须是 HTTP 429，不能改成 200 + 业务码（契约 0.3 与监控语义要求）")
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(exchange.getResponse().getHeaders().getFirst("Retry-After"))
                .as("Retry-After 必须与 interval-sec 同源：缺它客户端会立刻重试，值错了会在错误的时间重试")
                .isEqualTo(String.valueOf(properties.getIntervalSec()));

        MediaType contentType = exchange.getResponse().getHeaders().getContentType();
        assertThat(contentType).isNotNull();
        assertThat(contentType.isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();

        JsonNode body = MAPPER.readTree(exchange.getResponse().getBodyAsString().block());
        assertThat(body.get("code").asInt()).isEqualTo(ErrorCode.GATEWAY_RATE_LIMITED.getCode());
        assertThat(body.get("msg").asText()).isEqualTo(ErrorCode.GATEWAY_RATE_LIMITED.getMessage());
        assertThat(body.has("data")).as("Result 信封必须保留 data 字段").isTrue();
        assertThat(body.get("data").isNull()).isTrue();
    }

    private void blocked(MockServerWebExchange exchange, Throwable blockException) {
        assertThat(exceptionHandler)
                .as("SCA 自动装配没有注册 SentinelGatewayBlockExceptionHandler："
                        + "T1 依赖未接入，或 @ConditionalOnClass/REACTIVE 条件未满足")
                .isNotNull();
        assertCustomBlockHandlerRegistered();
        exceptionHandler.handle(exchange, blockException).block(Duration.ofSeconds(5));
    }

    /**
     * 容器里的 BlockRequestHandler 必须已经换成自定义实现。
     *
     * <p>⚠️ 这条不只是「有没有注入自定义 Handler」：SCA 默认的
     * {@link DefaultBlockRequestHandler} 链接的是 Spring 5 的
     * {@code ServerResponse.status(HttpStatus)}，这个重载在 Spring 6.1 已被移除，
     * 真机上会抛 {@code NoSuchMethodError}，429 变成「连接被提前关闭」。</p>
     */
    private void assertCustomBlockHandlerRegistered() {
        BlockRequestHandler handler = GatewayCallbackManager.getBlockHandler();
        assertThat(handler)
                .as("GatewayCallbackManager 里没有 BlockRequestHandler")
                .isNotNull();
        assertThat(handler)
                .as("仍是 SCA 默认 DefaultBlockRequestHandler：它在 Spring 6.1 上会 NoSuchMethodError，"
                        + "T2 必须注册自定义 Handler（body=Result 信封 + Retry-After）")
                .isNotInstanceOf(DefaultBlockRequestHandler.class);
    }

    private BlockRequestHandler customBlockHandler() {
        assertCustomBlockHandlerRegistered();
        return GatewayCallbackManager.getBlockHandler();
    }

    private MockServerWebExchange exchange(String path) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
    }
}
