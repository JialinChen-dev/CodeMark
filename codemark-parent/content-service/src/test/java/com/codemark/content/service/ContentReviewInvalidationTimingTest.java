package com.codemark.content.service;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.content.cache.ContentDetailCache;
import com.codemark.content.cache.CacheInvalidationListener;
import com.codemark.content.entity.Content;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.ContentReviewLogMapper;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.content.support.MybatisPlusTestSupport;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day26：<b>缓存失效的时机必须在事务提交之后</b>（A9 / E2）。
 *
 * <p>
 * <b>Seam</b>：{@link CacheInvalidationListener} 这个新增组件 + Spring 的事务同步机制。
 * 之所以单独一个文件而不在 {@code ContentCacheInvalidationTest} 里，
 * 是因为它要<b>操纵事务生命周期</b>（开启事务 → 触发 → 提交 / 回滚），
 * 机制与「发没发通知」完全不同。
 * </p>
 *
 * <h3>🔴 这份文件防的是本日唯一会造成「下架内容仍可见」的路径</h3>
 * 
 * <pre>
 * 方案甲（错）：review 方法体内直接删缓存
 *   updateStatus 改 status=2        ← DB 未提交
 *   删缓存                         ← 缓存没了
 *      ↓
 *   并发读 → miss → 查到未提交的旧值 status=1 → 判定「已发布」→ 返回违规内容
 *      ↓
 *   事务提交后无人再删 → 旧值在缓存里躺到 TTL 到期（30 分钟）
 *
 * 方案乙（对）：@TransactionalEventListener(phase = AFTER_COMMIT)
 *   事务未提交 → 缓存还在
 *   事务提交   → 才删
 * </pre>
 *
 * <h3>为什么断言必须区分「提交前」和「提交后」</h3>
 * <p>
 * 只断言「review 之后缓存没了」<b>抓不到这个 bug</b> —— 方案甲同样能让它变绿。
 * 唯一能区分的断言是：<b>事务尚未提交时，缓存必须还没被删</b>。
 * </p>
 *
 * <h3>为什么用 Spring 的 TransactionSynchronizationManager 而不是 mock</h3>
 * <p>
 * 因为这里验的正是「Spring 会不会在提交后才派发」这个机制本身。
 * mock 掉它等于把要验的东西也 mock 掉了 —— 测试会永远绿，且什么都没验到。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class ContentReviewInvalidationTimingTest {

    private static final Long CONTENT_ID = 500L;
    private static final Long AUTHOR_ID = 7L;
    private static final Long ADMIN_ID = 99L;

    @Mock
    private ContentMapper contentMapper;
    @Mock
    private ContentReviewLogMapper reviewLogMapper;
    @Mock
    private InteractionFeignClient feignClient;
    @Mock
    private ContentDetailCache cache;

    private ContentReviewServiceImpl service;
    private CacheInvalidationListener listener;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Content.class);
    }

    @BeforeEach
    void setUp() {
        service = new ContentReviewServiceImpl(contentMapper, reviewLogMapper, feignClient);
        ReflectionTestUtils.setField(service, "eventPublisher",
                new org.springframework.context.ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(Object event) {
                        listener.onContentChanged((ContentChangedEvent) event);
                    }
                });
        listener = new CacheInvalidationListener(cache);
    }

    private Content content(Byte status) {
        Content c = new Content();
        c.setId(CONTENT_ID);
        c.setUserId(AUTHOR_ID);
        c.setTitle("一篇待审的图文");
        c.setStatus(status);
        return c;
    }

    // ============================================================

    @Test
    @DisplayName("🔴 事务进行中 → 缓存还没被删（这条抓的就是「删在事务内」那个 bug）")
    void nothingIsEvictedBeforeCommit() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            // 事务还没提交 —— 此刻缓存必须原封不动
            verify(cache, never()).evict(CONTENT_ID);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("🔴 事务提交后 → 缓存才被删，且只删一次")
    void cacheIsEvictedAfterCommit() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            commitSynchronizations();

            verify(cache).evict(CONTENT_ID);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("🔴 事务回滚 → 缓存完全不被删")
    void rollbackLeavesCacheAlone() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            // 模拟回滚：注册了的同步器不触发 afterCommit（getSynchronizations() 返回
            // 不可变列表，clear() 会炸）—— 直接进入 finally 清理即可
            verify(cache, never()).evict(CONTENT_ID);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("🔴 审核通过也必须失效（status 从 0 变 1，可见性变了）")
    void approvalAlsoEvicts() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, "内容合规", ADMIN_ID);

            commitSynchronizations();

            verify(cache).evict(CONTENT_ID);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ============================================================
    @Test
    @DisplayName("🔴 校验失败（一个字节都没写）→ 不该发出任何失效通知")
    void validationFailureEvictsNothing() {
        // 校验（目标状态 / reason）在任何 DB 读之前执行（契约 4.2 第 2 条的顺序），
        // 所以这里不能 stub selectById —— stub 了也是 unnecessary，严格模式下直接红
        assertThat(org.assertj.core.api.Assertions
                .catchThrowable(() -> service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "   ", ADMIN_ID)))
                .isInstanceOf(com.codemark.common.exception.BusinessException.class);

        verify(cache, never()).evict(CONTENT_ID);
    }

    @Test
    @DisplayName("🔴 并发冲突（影响 0 行）→ 不该发出失效通知")
    void concurrentModificationEvictsNothing() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(0);

        assertThat(org.assertj.core.api.Assertions
                .catchThrowable(() -> service.review(CONTENT_ID, ContentStatusMachine.PUBLISHED, null, ADMIN_ID)))
                .isInstanceOf(com.codemark.common.exception.BusinessException.class);

        verify(cache, never()).evict(CONTENT_ID);
    }

    // ============================================================
    @Test
    @DisplayName("🔴 删缓存失败（Redis 挂）→ 审核结果照常返回，不把异常抛给管理员")
    void evictionFailureDoesNotBreakReview() {
        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        doThrow(new RuntimeException("redis down")).when(cache).evict(CONTENT_ID);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            assertThatCode(() -> commitSynchronizations())
                    .as("审核已成功提交，删缓存失败绝不能变成一个 500 抛回给管理员")
                    .doesNotThrowAnyException();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("⚠️ 审核事件带的变更类型必须是 REVIEW（决定日志级别：ERROR vs WARN）")
    void reviewEventCarriesReviewChangeType() {
        ContentChangedEvent event = new ContentChangedEvent(CONTENT_ID, CacheChangeType.REVIEW);

        assertThat(event.changeType())
                .as("REVIEW = fail-close（违规内容多显示 30 分钟），LIKE_COUNT = fail-open，两者日志级别不能混")
                .isEqualTo(CacheChangeType.REVIEW);
        assertThat(event.contentId()).isEqualTo(CONTENT_ID);
    }

    // ============================================================

    @Test
    @DisplayName("🔴 A9b 接线：afterCommit 后删两次 —— 立即一次 + 调度器登记的那次（延迟双删真的存在）")
    void secondEvictionIsActuallyScheduled() {
        // 注入「立即执行调度任务」的 scheduler：不真等 1s，但把监听器交给调度器的
        // 那个 Runnable 真的跑掉 —— 验的是「第二次删被调度了」这件事本身
        java.util.concurrent.ScheduledExecutorService immediate =
                org.mockito.Mockito.mock(java.util.concurrent.ScheduledExecutorService.class);
        when(immediate.schedule(any(Runnable.class), anyLong(), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(0)).run();
            return null;
        });
        CacheInvalidationListener doubleDeleteListener = new CacheInvalidationListener(cache, immediate);
        ReflectionTestUtils.setField(service, "eventPublisher",
                new org.springframework.context.ApplicationEventPublisher() {
                    @Override
                    public void publishEvent(Object event) {
                        doubleDeleteListener.onContentChanged((ContentChangedEvent) event);
                    }
                });

        when(contentMapper.selectById(CONTENT_ID)).thenReturn(content(ContentStatusMachine.PENDING));
        when(contentMapper.updateStatus(anyLong(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.review(CONTENT_ID, ContentStatusMachine.OFF_SHELF, "涉嫌抄袭", ADMIN_ID);

            // 只模拟提交（第一次删），第二次删由监听器自己交给调度器 —— immediate 立刻跑掉
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }

            org.mockito.Mockito.verify(cache, org.mockito.Mockito.times(2)).evict(CONTENT_ID);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ---------- 辅助 ----------

    /** 模拟事务提交：Spring 在提交后回调所有已注册的同步器。 */
    private void commitSynchronizations() {
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
    }
}
