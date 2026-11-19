package com.codemark.gateway.filter;

import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.BlockRequestHandler;
import com.alibaba.csp.sentinel.slots.block.authority.AuthorityException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.Result;
import com.codemark.gateway.config.SentinelFlowProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 网关被 Sentinel 拦截时的统一响应（Day34 T2）。
 *
 * <p>SCA 的自动装配会把容器里的这个 {@link BlockRequestHandler} Bean 注册进
 * {@code GatewayCallbackManager}，所以「Bean 存在」与「真的被使用」是两件事，
 * 由 {@code GatewayBlockHandlerTest} 走 {@code SentinelGatewayBlockExceptionHandler} 验证。</p>
 *
 * <p>⚠️ 网关规则会被 {@code GatewayRuleManager} 转换成参数流控规则，
 * 真实命中阈值抛出的是 {@code ParamFlowException}，不是服务层的 {@code FlowException}。
 * 两类 BlockException 都必须落到 429/9001，否则真机上限流一次都不会被正确返回。</p>
 */
@Component
public class GatewayBlockHandler implements BlockRequestHandler {

    private static final MediaType JSON_UTF8 =
            new MediaType(MediaType.APPLICATION_JSON, StandardCharsets.UTF_8);

    private final SentinelFlowProperties properties;

    public GatewayBlockHandler(SentinelFlowProperties properties) {
        this.properties = properties;
    }

    @Override
    public Mono<ServerResponse> handleRequest(ServerWebExchange exchange, Throwable ex) {
        // 响应已提交时不能再写，否则抛 "response already committed"，客户端拿到的是连接中断
        if (exchange.getResponse().isCommitted()) {
            return Mono.empty();
        }
        return writeBlockResponse(resolveErrorCode(ex));
    }

    private Mono<ServerResponse> writeBlockResponse(ErrorCode errorCode) {
        ServerResponse.BodyBuilder response = ServerResponse.status(errorCode.getHttpStatus())
                .contentType(JSON_UTF8);
        if (errorCode == ErrorCode.GATEWAY_RATE_LIMITED) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(properties.getIntervalSec()));
        }
        return response.body(BodyInserters.fromValue(Result.fail(errorCode)));
    }

    /**
     * 按异常类型分流，不按异常文案。
     *
     * <p>Degrade 是「服务现在不可用」，Authority 是「这个操作不允许」，都不能复用 429；
     * 其余 BlockException（Flow / ParamFlow / 未知）一律按限流拒绝 ——
     * 宁可返回 429，也不要静默 500。</p>
     */
    ErrorCode resolveErrorCode(Throwable ex) {
        if (ex instanceof DegradeException) {
            return ErrorCode.DOWNSTREAM_UNAVAILABLE;
        }
        if (ex instanceof AuthorityException) {
            return ErrorCode.FORBIDDEN;
        }
        return ErrorCode.GATEWAY_RATE_LIMITED;
    }
}
