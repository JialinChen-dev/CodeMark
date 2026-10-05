package com.codemark.interaction.service.impl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 弹幕发送频控（契约 3.7 的 3006，429）。
 *
 * <h3>⚠️ 这是 MVP 实现，Day28 引入 Redisson 后必须替换</h3>
 * 原因：计数存在<b>本进程内存</b>里，两个后果 ——
 * ① 多实例下各算各的：用户连击 3 次打到 3 个实例，每个实例都只记 1 次，
 *    于是「窗口内最多 N 条」实际变成了「每实例 N 条」，限流形同虚设；
 * ② 重启归零：限流能被重启绕过。
 *
 * <p>为什么今天不用 Redis：{@code interaction-service} 的启动类<b>显式排除</b>了
 * {@code RedisAutoConfiguration}，且依赖树里没有客户端 starter ——
 * 此时引入 Redis 会让服务在没有 Redis 的机器上直接起不来，
 * 而 Day28 才做「限流 + 缓存」那一整套。</p>
 *
 * <h3>为什么固定窗口而不是滑动窗口</h3>
 * 固定窗口在窗口边界有「两次连击间隔 &lt; 窗口但跨过边界」的双倍放行。
 * 对弹幕这种场景可接受（真正要防的是连击刷屏，不是精确限流），
 * 而滑动窗口要用 Redis ZSET 或本地排序队列，复杂度与收益不成比例。
 *
 * <h3>为什么用 INCR 语义而不是查了再决定</h3>
 * 「先查再用」在并发下是 TOCTOU：两个请求同时查到 count=1，都放行，
 * 于是 N 条的上限变成 2N。这与 Day21 点赞踩的是同一类坑，
 * 只不过这里没有数据库唯一索引可依赖，只能靠 {@code compute} 的原子性。
 */
public class DanmakuRateLimiter {

    /** 契约 3.7 只说「过于频繁」，窗口大小是实现选择。10 秒能挡住连击又不至于误伤正常发弹幕的人 */
    private static final long WINDOW_MILLIS = 10_000L;
    /** 窗口内最多几条 */
    private static final int MAX_PER_WINDOW = 3;

    /** userId → 该用户本窗口的计数（含时间戳，过期即重置） */
    private final Map<Long, Window> counters = new ConcurrentHashMap<>();

    private record Window(long startedAt, int count) {
    }

    /**
     * 检查并占用一次配额，超限直接抛 3006。
     *
     * <p>抛异常而不是返回 boolean：调用点是「发弹幕」这条主流程，
     * 返回 boolean 会让调用点写成 {@code if (!limiter.allow()) throw ...} ——
     * 把「拒绝」这个业务决策散到每个调用点。卫语句直接抛更干净。</p>
     */
    public void checkAndConsume(Long userId) {
        boolean exceeded = compute(userId);
        if (exceeded) {
            throw new com.codemark.common.exception.BusinessException(
                    com.codemark.common.exception.ErrorCode.DANMAKU_TOO_FREQUENT);
        }
    }

    /**
     * 用 {@code compute} 的原子性做「计数 + 判断」。
     *
     * <p>为什么必须是 {@code compute} 而不是 get-then-put：
     * {@code compute} 对同一 key 的写入在 map 上是原子的，
     * get-then-put 会有两个线程读到同一个旧值各加 1。</p>
     */
    private boolean compute(Long userId) {
        long now = System.currentTimeMillis();
        Window updated = counters.compute(userId, (key, current) -> {
            if (current == null || now - current.startedAt() >= WINDOW_MILLIS) {
                // 窗口已过或首次：重新开一个窗口
                return new Window(now, 1);
            }
            return new Window(current.startedAt(), current.count() + 1);
        });
        return updated.count() > MAX_PER_WINDOW;
    }

    /** 当前窗口已用量。测试与运维查询用。 */
    public int currentCount(Long userId) {
        Window current = counters.get(userId);
        if (current == null || System.currentTimeMillis() - current.startedAt() >= WINDOW_MILLIS) {
            return 0;
        }
        return current.count();
    }
}