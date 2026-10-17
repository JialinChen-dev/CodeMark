package com.codemark.content.cache;

import com.github.benmanes.caffeine.cache.Ticker;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 测试用假时钟：手动推进纳秒，替代真实 sleep 验证本地 TTL 过期（B7）。
 * sleep 式测试既慢又 flaky，Caffeine 的 ticker 注入点就是为此存在的。
 */
final class FakeTicker implements Ticker {

    private final AtomicLong nanos = new AtomicLong();

    void advanceSeconds(long seconds) {
        nanos.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
    }

    @Override
    public long read() {
        return nanos.get();
    }
}
