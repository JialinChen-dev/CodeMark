package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.interaction.service.impl.DanmakuRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 弹幕发送频控（契约 3.7 的 3006 / 429）。
 *
 * <p>Seam：{@link DanmakuRateLimiter}。</p>
 *
 * <p>⚠️ 窗口是 10 秒，所以测试里<b>不能真的等</b> —— 只验「窗口内放行 N 次、
 * 第 N+1 次被拒」，以及「按 userId 分桶」（A 连点不该影响 B）。
 * 窗口过期这条<b>不写测试</b>：它需要真的 sleep 10 秒，
 * 而它验的是 {@code System.currentTimeMillis()} 的比较，不是我们的逻辑。
 * 真要验窗口滚动，把窗口做成可注入的参数再测。</p>
 */
class DanmakuRateLimiterTest {

    private static final long ALICE = 1L;
    private static final long BOB = 2L;

    private DanmakuRateLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new DanmakuRateLimiter();
    }

    @Test
    @DisplayName("窗口内前 3 次放行，第 4 次抛 3006")
    void rejectsOnFourth() {
        limiter.checkAndConsume(ALICE);
        limiter.checkAndConsume(ALICE);
        limiter.checkAndConsume(ALICE);

        assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(ErrorCode.DANMAKU_TOO_FREQUENT.getCode());
    }

    @Test
    @DisplayName("按 userId 分桶：A 被限流不影响 B")
    void isolatesByUser() {
        for (int i = 0; i < 3; i++) {
            limiter.checkAndConsume(ALICE);
        }
        assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                .isInstanceOf(BusinessException.class);

        // Bob 完全独立：限流是「防某个人刷屏」，不是「防系统被刷」
        limiter.checkAndConsume(BOB);
        assertThat(limiter.currentCount(BOB)).isEqualTo(1);
    }

    @Test
    @DisplayName("超限后计数继续涨（不在上限处卡住）")
    void keepsCountingAfterLimit() {
        for (int i = 0; i < 6; i++) {
            try {
                limiter.checkAndConsume(ALICE);
            } catch (BusinessException ignored) {
                // 只关心计数是否继续
            }
        }

        // 如果实现改成「超限就不计数」，这个数会停在 3；
        // 而窗口滚动依赖计数继续涨，所以必须继续
        assertThat(limiter.currentCount(ALICE)).isEqualTo(6);
    }

    @Test
    @DisplayName("从没见过的人 → 计数为 0")
    void unknownUserHasZeroCount() {
        assertThat(limiter.currentCount(999L)).isZero();
    }
}