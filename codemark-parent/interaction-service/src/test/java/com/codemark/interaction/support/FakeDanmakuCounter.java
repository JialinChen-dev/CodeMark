package com.codemark.interaction.support;

import com.codemark.interaction.service.impl.DanmakuCounter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link DanmakuCounter} 的内存替身：语义与真实 Redis 对齐（原子自增 + 窗口过期），
 * 可切到"不可用"以驱动降级路径。仅测试用，不进生产。
 */
public class FakeDanmakuCounter implements DanmakuCounter {

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final List<Long> observedTtls = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger successfulIncrements = new AtomicInteger();
    private final AtomicInteger getCalls = new AtomicInteger();
    private volatile boolean available = true;

    private record Window(long count, long expiresAt) {
    }

    @Override
    public long incrementAndGet(String key, long windowMillis) {
        attempts.incrementAndGet();
        if (!available) {
            throw new DanmakuCounter.UnavailableException("替身：计数后端不可用");
        }
        observedTtls.add(windowMillis);
        long now = System.currentTimeMillis();
        Window updated = windows.compute(key, (k, current) ->
                current == null || now >= current.expiresAt()
                        ? new Window(1L, now + windowMillis)
                        : new Window(current.count() + 1, current.expiresAt()));
        successfulIncrements.incrementAndGet();
        return updated.count();
    }

    @Override
    public long get(String key) {
        getCalls.incrementAndGet();
        if (!available) {
            throw new DanmakuCounter.UnavailableException("替身：计数后端不可用");
        }
        Window current = windows.get(key);
        if (current == null || System.currentTimeMillis() >= current.expiresAt()) {
            return 0L;
        }
        return current.count();
    }

    /** 切到不可用：之后每次调用都抛 {@code UnavailableException} */
    public void setAvailable(boolean available) {
        this.available = available;
    }

    /** 尝试次数（含失败），用来证明"降级不粘滞、每次都先试后端" */
    public int attempts() {
        return attempts.get();
    }

    /** 成功自增次数 */
    public int successfulIncrements() {
        return successfulIncrements.get();
    }

    /** get 调用次数，用来证明判定路径不做"先查后增" */
    public int getCalls() {
        return getCalls.get();
    }

    /** 每次成功自增时被传入的窗口毫秒，用来证明 key 不会永不过期 */
    public List<Long> observedTtls() {
        return List.copyOf(observedTtls);
    }
}
