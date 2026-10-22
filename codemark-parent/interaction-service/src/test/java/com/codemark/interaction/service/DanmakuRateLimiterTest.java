package com.codemark.interaction.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.interaction.service.impl.DanmakuRateLimiter;
import com.codemark.interaction.support.FakeDanmakuCounter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 弹幕限流契约测试（Day28，TDD 先行）。预期来自契约 3.7 与 Day28 计划 §4/§5，
 * 不从实现推导；seam = {@link DanmakuRateLimiter} 的公开方法。
 *
 * <p>⚠️ 当前是红灯（未实现）：依赖 {@code DanmakuCounter} 端口与 {@code ErrorCode} 3010，
 * 二者随 T3 落地。
 */
class DanmakuRateLimiterTest {

    private static final long ALICE = 1L;
    private static final long BOB = 2L;

    /** 契约 3.7 只说"过于频繁"，窗口与阈值是实现选择；这两个数字就是当前的对外口径 */
    private static final int MAX_PER_WINDOW = 3;
    private static final long WINDOW_MILLIS = 10_000L;
    /** 降级期阈值 = 主阈值 / 2（更保守），保证"能发但更严" */
    private static final int DEGRADED_MAX_PER_WINDOW = MAX_PER_WINDOW / 2;

    private FakeDanmakuCounter counter;
    private DanmakuRateLimiter limiter;

    @BeforeEach
    void setUp() {
        counter = new FakeDanmakuCounter();
        limiter = new DanmakuRateLimiter(counter);
    }

    @Nested
    @DisplayName("主路径：计数后端可用时，按共享计数限流")
    class BackendAvailable {

        @Test
        @DisplayName("窗口内前 3 条放行，第 4 条抛 3006（429）")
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
        @DisplayName("超限后计数继续涨，不在上限处卡住（窗口滚动依赖它）")
        void keepsCountingAfterLimit() {
            for (int i = 0; i < 6; i++) {
                consumeIgnoringRejection(ALICE);
            }

            assertThat(limiter.currentCount(ALICE)).isEqualTo(6);
        }

        @Test
        @DisplayName("按 userId 分桶：A 被限流不影响 B")
        void isolatesByUser() {
            for (int i = 0; i < 3; i++) {
                limiter.checkAndConsume(ALICE);
            }
            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class);

            limiter.checkAndConsume(BOB);

            assertThat(limiter.currentCount(BOB)).isEqualTo(1);
        }

        @Test
        @DisplayName("从没见过的人 → 计数为 0")
        void unknownUserHasZeroCount() {
            assertThat(limiter.currentCount(999L)).isZero();
        }

        @Test
        @DisplayName("每次判定恰好一次原子自增，禁止『先查后增』")
        void incrementsExactlyOncePerAttempt() {
            consumeIgnoringRejection(ALICE);
            consumeIgnoringRejection(ALICE);
            consumeIgnoringRejection(ALICE);
            consumeIgnoringRejection(ALICE);

            assertThat(counter.attempts()).isEqualTo(4);
            assertThat(counter.getCalls()).isZero();
        }

        @Test
        @DisplayName("每次自增都必须带上窗口 TTL（=10s），key 不会永不过期")
        void alwaysCarriesWindowTtl() {
            limiter.checkAndConsume(ALICE);

            assertThat(counter.observedTtls()).containsExactly(WINDOW_MILLIS);
        }

        @Test
        @DisplayName("并发 8 个同用户请求 → 恰好 3 个放行、5 个被拒")
        void concurrentAttemptsAllowExactlyMax() throws Exception {
            int threads = 8;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            AtomicInteger allowed = new AtomicInteger();
            AtomicInteger rejected = new AtomicInteger();

            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        limiter.checkAndConsume(ALICE);
                        allowed.incrementAndGet();
                    } catch (BusinessException rejectedByLimiter) {
                        rejected.incrementAndGet();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            pool.shutdown();

            assertThat(allowed.get()).isEqualTo(MAX_PER_WINDOW);
            assertThat(rejected.get()).isEqualTo(threads - MAX_PER_WINDOW);
            assertThat(allowed.get() + rejected.get()).isEqualTo(threads);
        }
    }

    @Nested
    @DisplayName("计数后端不可用：降级为本地保守计数，既不放行无限、也不一刀切拒绝")
    class BackendUnavailable {

        @BeforeEach
        void backendDown() {
            counter.setAvailable(false);
        }

        @Test
        @DisplayName("第一条必须能发出去，第二条抛 3010（503）——降级不是拒服务")
        void degradesInsteadOfRefusingEveryone() {
            limiter.checkAndConsume(ALICE);

            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.DANMAKU_RATE_LIMIT_DEGRADED.getCode());
        }

        @Test
        @DisplayName("降级期的拒绝码不得复用『发送过于频繁』（用户引导不同）")
        void degradedRejectionHasItsOwnCode() {
            limiter.checkAndConsume(ALICE);

            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isNotEqualTo(ErrorCode.DANMAKU_TOO_FREQUENT.getCode());
        }

        @Test
        @DisplayName("降级期仍按 userId 分桶：A 用满不影响 B")
        void stillIsolatesByUserWhileDegraded() {
            limiter.checkAndConsume(ALICE);
            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class);

            limiter.checkAndConsume(BOB);

            assertThat(limiter.currentCount(BOB)).isEqualTo(1);
        }

        @Test
        @DisplayName("降级阈值比主路径更保守（=主阈值/2），不能等于主阈值")
        void degradedThresholdIsStricter() {
            for (int i = 0; i < DEGRADED_MAX_PER_WINDOW; i++) {
                limiter.checkAndConsume(ALICE);
            }

            assertThat(limiter.currentCount(ALICE)).isEqualTo(DEGRADED_MAX_PER_WINDOW);
            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Nested
    @DisplayName("后端恢复：回到共享计数，降级不粘滞")
    class BackendRecovered {

        @Test
        @DisplayName("先坏后好：恢复后的调用重新去试后端（不记忆上次降级）")
        void retriesBackendAfterRecovery() {
            counter.setAvailable(false);
            limiter.checkAndConsume(ALICE);
            int attemptsWhileDown = counter.attempts();

            counter.setAvailable(true);
            limiter.checkAndConsume(ALICE);

            assertThat(counter.attempts()).isGreaterThan(attemptsWhileDown);
            assertThat(counter.successfulIncrements()).isPositive();
        }

        @Test
        @DisplayName("恢复后按主阈值判定、不再抛 3010（降级期放行的那一条不占共享配额）")
        void usesSharedThresholdAfterRecovery() {
            counter.setAvailable(false);
            limiter.checkAndConsume(ALICE);
            counter.setAvailable(true);

            for (int i = 0; i < MAX_PER_WINDOW; i++) {
                limiter.checkAndConsume(ALICE);
            }

            assertThat(limiter.currentCount(ALICE)).isEqualTo(MAX_PER_WINDOW);
            assertThatThrownBy(() -> limiter.checkAndConsume(ALICE))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getCode())
                    .isEqualTo(ErrorCode.DANMAKU_TOO_FREQUENT.getCode());
        }
    }

    private void consumeIgnoringRejection(long userId) {
        try {
            limiter.checkAndConsume(userId);
        } catch (BusinessException rejectedByLimiter) {
            // 计数是否继续增长与本断言无关
        }
    }
}
