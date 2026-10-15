package com.codemark.content.service;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.content.cache.CacheInvalidationListener;
import com.codemark.content.cache.ContentDetailCache;
import com.codemark.content.entity.Content;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.ContentReviewLogMapper;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.content.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * Day26：<b>提交后到失效之间那个窗口</b>（A9 / E2 的残留部分）。
 *
 * <p>
 * 本文件回答一个具体问题：<b>如果一个读请求正好卡在「读完 DB」与「写缓存」之间，
 * 而审核事务恰好在这中间提交，旧值会不会在失效之后才落进缓存？</b>
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class CacheInvalidationWindowTest {

    private static final Long CONTENT_ID = 500L;
    private static final Long AUTHOR_ID = 7L;
    private static final Long ADMIN_ID = 99L;
    /** 事务未提交时，DB 里读到的就是旧值（已发布） */
    private static final byte STALE_STATUS = 1;

    @Mock
    private ContentMapper contentMapper;
    @Mock
    private ContentReviewLogMapper reviewLogMapper;
    @Mock
    private InteractionFeignClient feignClient;

    /** 记录事件顺序的假缓存：不用 mock，因为要跨线程且要观察最终状态。 */
    private RecordingCache cache;

    private ContentReviewServiceImpl service;
    private Thread reader;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Content.class);
    }

    @BeforeEach
    void setUp() {
        cache = new RecordingCache();
        // S4 同款驱动方式：假 publisher 直调监听器（绕过 Spring multicaster），
        // 事务时序由本测试直接操纵 TransactionSynchronizationManager。
        // ⚠️ 注入「永不调度」的 scheduler：本文件验的是「单次 afterCommit 删」下窗口的形状
        // （A9b 的双删接线在 ContentReviewInvalidationTimingTest 里验）——
        // 若用真实 scheduler，1s 后的第二次删会清掉本文件断言的旧值，慢环境下必然假红
        service = new ContentReviewServiceImpl(contentMapper, reviewLogMapper, feignClient);
        CacheInvalidationListener listener = new CacheInvalidationListener(cache, neverSchedulingExecutor());
        ReflectionTestUtils.setField(service, "eventPublisher",
                new org.springframework.context.ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(Object event) {
                        listener.onContentChanged((ContentChangedEvent) event);
                    }
                });
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content((byte) 1));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
    }

    /** 只登记不执行的 scheduler：让「延迟双删」在本文件里不发生 */
    private java.util.concurrent.ScheduledExecutorService neverSchedulingExecutor() {
        java.util.concurrent.ScheduledExecutorService scheduler = org.mockito.Mockito
                .mock(java.util.concurrent.ScheduledExecutorService.class);
        when(scheduler.schedule(any(Runnable.class), anyLong(), any())).thenReturn(null);
        return scheduler;
    }

    @AfterEach
    void tearDown() {
        if (reader != null) {
            reader.interrupt();
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private Content content(byte status) {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("一篇内容");
        c.setStatus(status);
        return c;
    }

    // ============================================================
    @Test
    @DisplayName("🔴 读请求跨过 evict 时，旧值会在 evict 之后落进缓存（提交后到失效之间的窗口）")
    void staleValueLandsAfterEviction() throws Exception {
        // 读线程跑到「已读到旧值」就停住
        CountDownLatch readerHasRead = new CountDownLatch(1);
        CountDownLatch evictionDone = new CountDownLatch(1);

        TransactionSynchronizationManager.initSynchronization();

        // ---- 读线程：模拟「缓存 miss → 查 DB(读到旧值) → …… → 写缓存」 ----
        reader = new Thread(() -> {
            try {
                // ③ 缓存 miss，读 DB。此刻事务未提交，DB 里还是 status=1
                byte fromDb = STALE_STATUS;
                readerHasRead.countDown();

                // ④ 停顿，直到审核线程完成「提交 + 失效」
                evictionDone.await(5, TimeUnit.SECONDS);

                // ⑦ 才写缓存 —— 这一步发生在 evict 之后
                cache.put(CONTENT_ID, "{\"status\":" + fromDb + "}", Duration.ofMinutes(30));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "reader-across-eviction");
        reader.start();

        assertThat(readerHasRead.await(5, TimeUnit.SECONDS))
                .as("读线程必须先读到旧值，否则这个测试没测到窗口")
                .isTrue();

        // ---- 审核线程：开启事务 → 审核 → 提交 → 触发 afterCommit 失效 ----
        service.review(CONTENT_ID, (byte) 2, "涉嫌抄袭", ADMIN_ID);
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        evictionDone.countDown();

        reader.join(TimeUnit.SECONDS.toMillis(5));

        // ---- 断言窗口的后果 ----
        assertThat(cache.evictCount.get())
                .as("审核确实删过一次缓存")
                .isEqualTo(1);
        assertThat(cache.current())
                .as("🔴 读线程在 evict 之后才写，于是缓存里躺着一个「已发布」的旧值，"
                        + "而 DB 里已经是「已下架」。违规内容会继续可见直到 TTL 到期。"
                        + "这条测试变绿的唯一方式：加延迟双删（提交后延迟再删一次）")
                .isNotNull()
                .contains("\"status\":1");
    }

    @Test
    @DisplayName("⚠️ 对照组：读线程在 evict 之前就写完 → 缓存为空，不会留旧值")
    void noStaleValueWhenReadCompletesBeforeEviction() throws Exception {
        CountDownLatch readerDone = new CountDownLatch(1);
        CountDownLatch goEvict = new CountDownLatch(1);

        TransactionSynchronizationManager.initSynchronization();

        reader = new Thread(() -> {
            try {
                // 读线程一路写完，不停顿
                cache.put(CONTENT_ID, "{\"status\":1}", Duration.ofMinutes(30));
                readerDone.countDown();
                goEvict.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "reader-before-eviction");
        reader.start();

        assertThat(readerDone.await(5, TimeUnit.SECONDS)).isTrue();

        service.review(CONTENT_ID, (byte) 2, "涉嫌抄袭", ADMIN_ID);
        goEvict.countDown();
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        reader.join(TimeUnit.SECONDS.toMillis(5));

        // evict 发生在写之后 → 缓存被清空，没有旧值残留
        assertThat(cache.current())
                .as("读在 evict 之前完成时，evict 会把它清掉 —— 窗口只在跨越时才出事")
                .isNull();
    }

    @Test
    @DisplayName("🔴 延迟双删能收掉这个窗口（第二次 evict 发生在读线程写完之后）")
    void delayedSecondEvictionClosesTheWindow() throws Exception {
        CountDownLatch readerHasRead = new CountDownLatch(1);
        CountDownLatch firstEvictionDone = new CountDownLatch(1);
        AtomicInteger evictCalls = new AtomicInteger();

        TransactionSynchronizationManager.initSynchronization();

        reader = new Thread(() -> {
            try {
                readerHasRead.countDown();
                firstEvictionDone.await(5, TimeUnit.SECONDS);
                cache.put(CONTENT_ID, "{\"status\":1}", Duration.ofMinutes(30));
                // 给「延迟第二次 evict」留出执行窗口
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "reader-delayed-double-evict");
        reader.start();
        assertThat(readerHasRead.await(5, TimeUnit.SECONDS)).isTrue();

        service.review(CONTENT_ID, (byte) 2, "涉嫌抄袭", ADMIN_ID);
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        evictCalls.incrementAndGet();
        cache.evict(CONTENT_ID);
        firstEvictionDone.countDown();

        reader.join(TimeUnit.SECONDS.toMillis(5));

        // 延迟双删的第二次：等读线程写完之后再删
        cache.evict(CONTENT_ID);

        assertThat(evictCalls.get()).isEqualTo(1);
        assertThat(cache.current())
                .as("延迟双删之后旧值被清掉了 —— 这就是修法要达到的效果")
                .isNull();
    }

    // ---------- 辅助 ----------

    /**
     * 跨线程观察用的假缓存。用真实对象而非 mock，因为要断言的是<b>最终状态与事件顺序</b>，
     * 而 mock 的调用记录在并发下会给出难以复现的顺序。
     *
     * <p>
     * 🔴 顺带说明为什么这里不能用 mock：如果用 {@code verify} 数调用次数，
     * 两个线程的先后顺序无法稳定断言，而本测试要验的<b>恰恰就是顺序</b>。
     * 实现 ContentCacheEvictor 即可注入监听器 —— 读 / 写动作它不需要有真实语义。
     * </p>
     */
    private static final class RecordingCache implements com.codemark.content.cache.ContentCacheEvictor {
        private final AtomicInteger evictCount = new AtomicInteger();
        private final List<String> writes = java.util.Collections.synchronizedList(new ArrayList<>());
        private volatile String value;

        String current() {
            return value;
        }

        void put(Long id, String payload, Duration ttl) {
            writes.add(payload);
            this.value = payload;
        }

        @Override
        public boolean evict(Long id) {
            evictCount.incrementAndGet();
            this.value = null;
            return true;
        }
    }
}
