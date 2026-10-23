package com.codemark.content.cache;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2 验收：第二次删的延迟必须覆盖最坏读路径。
 *
 * <p>Seam：{@link CacheInvalidationListener#onContentChanged} + 注入的 scheduler。
 * 不测实现常量，测「监听器实际交给 scheduler 的延迟」—— 改常量或改调度方式都逃不掉。</p>
 *
 * <p>Oracle 来自验收契约：content-service 的 Feign 超时为 user-service read 2000ms、
 * interaction-service read 1000ms（application.yml），加 DB/组装余量，最坏读路径 ≥ 3s。
 * 当前 1s 会让慢读线程在第二次删之后才回填旧值。</p>
 *
 * <p>2026-10-22 范围拍板：T2 已移出今天，本类 `@Disabled` 保留用例，待后续排期恢复。</p>
 */
@Disabled("T2 第二次删延迟：2026-10-22 拍板移出今天范围，待后续排期恢复")
class CacheInvalidationDelayTest {

    private static final Long CONTENT_ID = 301L;

    @Test
    @DisplayName("T2：第二次删延迟必须 >= 3s（当前 1s 不够覆盖最坏读路径）")
    void secondDeleteDelayCoversWorstCaseReadPath() {
        ContentCacheEvictor cache = mock(ContentCacheEvictor.class);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        when(cache.evict(CONTENT_ID)).thenReturn(true);

        CacheInvalidationListener listener = new CacheInvalidationListener(cache, scheduler);
        listener.onContentChanged(new ContentChangedEvent(CONTENT_ID, CacheChangeType.REVIEW));

        ArgumentCaptor<Long> delayMs = ArgumentCaptor.forClass(Long.class);
        verify(scheduler).schedule(any(Runnable.class), delayMs.capture(), eq(TimeUnit.MILLISECONDS));

        assertThat(delayMs.getValue())
                .as("最坏读路径 = user-service read 2s + interaction-service read 1s + DB；"
                        + "延迟必须不小于 3s，否则慢读会在第二次删之后回填旧值")
                .isGreaterThanOrEqualTo(3_000L);
        verify(cache).evict(CONTENT_ID);
    }
}
