package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 弹幕发送频控（契约 3.7 的 3006）。计数走 {@link DanmakuCounter}（Redis 共享计数，Day28
 * 替换掉原来的本进程 ConcurrentHashMap）；后端不可用时降级为本进程的更保守计数。
 */
public class DanmakuRateLimiter {

    /** 契约 3.7 只说"过于频繁"，窗口大小是实现选择：10 秒能挡住连击又不至于误伤正常发弹幕的人 */
    private static final long WINDOW_MILLIS = 10_000L;
    /** 窗口内最多几条（主路径，共享计数） */
    private static final int MAX_PER_WINDOW = 3;
    /** 降级期阈值 = 主阈值的一半：后端不可用时收紧，而不是放开或全拒 */
    private static final int DEGRADED_MAX_PER_WINDOW = MAX_PER_WINDOW / 2;
    /** KEY_PREFIX 与缓存 key（codemark:content:detail:）分开：运维 SCAN 清理时不会误删在用的 key */
    private static final String KEY_PREFIX = "codemark:limit:danmaku:";

    private final DanmakuCounter counter;
    /** 降级期的本进程窗口（后端不可用时才用），阈值同 DEGRADED_MAX_PER_WINDOW */
    private final Map<Long, Window> degradedWindows = new ConcurrentHashMap<>();

    public DanmakuRateLimiter(DanmakuCounter counter) {
        this.counter = counter;
    }

    private record Window(long startedAt, int count) {
    }

    private enum Decision {
        ALLOWED, OVER_LIMIT, DEGRADED_OVER_LIMIT
    }

    /**
     * 检查并占用一次配额：放行，或按超限原因抛 3006（429）/ 3010（503）。
     *
     * <p>整条路径没有等待也没有阻塞 —— 每次判定只有一次原子自增（或一次本地计数）。
     * 弹幕是高并发路径，用带等待时间的锁做限流会把线程堆在锁上，那是刻意避开的做法。</p>
     */
    public void checkAndConsume(Long userId) {
        throwIfRejected(decide(userId));
    }

    /** 当前窗口已用量：主路径读共享计数；后端不可用时读本进程的降级计数 */
    public int currentCount(Long userId) {
        try {
            return (int) counter.get(KEY_PREFIX + userId);
        } catch (DanmakuCounter.UnavailableException backendDown) {
            return degradedCount(userId, 0);
        }
    }

    private Decision decide(Long userId) {
        try {
            return overLimit(counter.incrementAndGet(KEY_PREFIX + userId, WINDOW_MILLIS));
        } catch (DanmakuCounter.UnavailableException backendDown) {
            // 降级：后端不可用时收紧阈值但仍放行 —— 全拒等于把可用性交给一个非核心依赖
            return degradedOverLimit(userId);
        }
    }

    private Decision overLimit(long count) {
        return count > MAX_PER_WINDOW ? Decision.OVER_LIMIT : Decision.ALLOWED;
    }

    private Decision degradedOverLimit(Long userId) {
        return degradedCount(userId, 1) > DEGRADED_MAX_PER_WINDOW
                ? Decision.DEGRADED_OVER_LIMIT
                : Decision.ALLOWED;
    }

    /** 卫语句收口：拒绝时按原因选码，3006 是"你发太快"，3010 是"我们现在发不出去" */
    private void throwIfRejected(Decision decision) {
        if (decision == Decision.ALLOWED) {
            return;
        }
        throw new BusinessException(decision == Decision.OVER_LIMIT
                ? ErrorCode.DANMAKU_TOO_FREQUENT
                : ErrorCode.DANMAKU_RATE_LIMIT_DEGRADED);
    }

    /**
     * 降级期的本进程窗口计数。{@code quotaIncrement} 传 1 = 占用一次配额，传 0 = 只读不占。
     *
     * <p>窗口起点固定在第一次发送、超限后计数继续涨 —— 与共享计数同一套语义；
     * 阈值与窗口常量都从同一个来源推导，避免主路径与降级路径各写一份数字后慢慢漂移。</p>
     */
    private int degradedCount(Long userId, int quotaIncrement) {
        long now = System.currentTimeMillis();
        Window updated = degradedWindows.compute(userId, (key, current) ->
                current == null || now - current.startedAt() >= WINDOW_MILLIS
                        ? new Window(now, quotaIncrement)
                        : new Window(current.startedAt(), current.count() + quotaIncrement));
        return updated.count();
    }
}
