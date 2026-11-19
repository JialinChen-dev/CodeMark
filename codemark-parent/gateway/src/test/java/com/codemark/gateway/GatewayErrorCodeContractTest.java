package com.codemark.gateway;

import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.Result;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关错误码契约的守卫测试（Day34 第一阶段）。
 *
 * <p>这几个码在 Day34 之前就存在，第一阶段<b>只允许使用、不允许改</b>：
 * 9001/429 是「网关限流」，9002/503 是「下游不可用」，4003/403 是「操作不被允许」。
 * 前端 {@code error-codes.ts} 和 {@code api.md} 0.5 已经按这套映射写死，
 * 网关的限流响应如果另起一套码，前端只能显示「未知错误」，排查时也看不出是谁拒的。</p>
 *
 * <p>这是回归测试：现在就应该是绿的。它守的是「实现阶段不要顺手改枚举」，
 * 而不是「限流功能已经做完」。</p>
 */
class GatewayErrorCodeContractTest {

    @Test
    @DisplayName("9001 = 网关限流 / 429（限流响应的唯一业务码）")
    void gatewayRateLimitedContract() {
        ErrorCode code = ErrorCode.GATEWAY_RATE_LIMITED;

        assertThat(code.getCode()).isEqualTo(9001);
        assertThat(code.getMessage()).isEqualTo("网关限流");
        assertThat(code.getHttpStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    @DisplayName("9002 = 下游服务不可用 / 503（降级态）")
    void downstreamUnavailableContract() {
        ErrorCode code = ErrorCode.DOWNSTREAM_UNAVAILABLE;

        assertThat(code.getCode()).isEqualTo(9002);
        assertThat(code.getMessage()).isEqualTo("下游服务不可用");
        assertThat(code.getHttpStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    @DisplayName("4003 = 该操作不被允许 / 403（Sentinel Authority 降级用）")
    void forbiddenContract() {
        ErrorCode code = ErrorCode.FORBIDDEN;

        assertThat(code.getCode()).isEqualTo(4003);
        assertThat(code.getMessage()).isEqualTo("该操作不被允许");
        assertThat(code.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("Result.fail(ErrorCode) 的 msg 来自枚举，避免文案在两处各抄一遍")
    void resultFailureUsesEnumMessage() {
        Result<Void> result = Result.fail(ErrorCode.GATEWAY_RATE_LIMITED);

        assertThat(result.getCode()).isEqualTo(9001);
        assertThat(result.getMsg()).isEqualTo("网关限流");
        // 信封必须有 data 字段且为 null：前端与下游都按这个字段名解析
        assertThat(result.getData()).isNull();
    }
}
