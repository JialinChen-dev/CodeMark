package com.codemark.content.cache;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 缓存失效监听器：收到 {@link ContentChangedEvent} 后删缓存（A9 / A9b）。
 *
 */
@Slf4j
@Component
public class CacheInvalidationListener {

    /** 延迟双删的第二次删除延迟；毫秒级窗口的十倍余量 */
    static final long SECOND_DELETE_DELAY_MS = 1000;

    private final ContentCacheEvictor cache;
    private final ScheduledExecutorService secondDeleteScheduler;

    /** daemon 线程随 JVM 退出；任务只有一次 DEL，单线程足够 */
    @Autowired
    public CacheInvalidationListener(ContentCacheEvictor cache) {
        this(cache, Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "cache-second-delete");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /** 测试注入点：注入受控 scheduler，不靠真实 1s 等待来验双删接线 */
    public CacheInvalidationListener(ContentCacheEvictor cache, ScheduledExecutorService secondDeleteScheduler) {
        this.cache = cache;
        this.secondDeleteScheduler = secondDeleteScheduler;
        if (cache instanceof ContentDetailCache detailCache) {
            detailCache.logIfDisabled();
        }
    }

    /** 事务同步活跃 → 提交后删；无事务（autocommit 写）→ 立即删 */
    @EventListener
    public void onContentChanged(ContentChangedEvent event) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictNowThenLater(event);
                }
            });
            return;
        }
        evictNowThenLater(event);
    }

    private void evictNowThenLater(ContentChangedEvent event) {
        evictSafely(event);
        secondDeleteScheduler.schedule(
                () -> evictSafely(event), SECOND_DELETE_DELAY_MS, TimeUnit.MILLISECONDS);
    }

    /** 删失败按变更类型分级记日志（§4.5），绝不抛 */
    private void evictSafely(ContentChangedEvent event) {
        try {
            if (!cache.evict(event.contentId())) {
                if (event.changeType() == CacheChangeType.REVIEW) {
                    log.error("下架/过审内容的缓存删除失败，旧可见性最多残留到 TTL 到期，需人工核查 "
                            + "contentId={}", event.contentId());
                } else {
                    log.warn("计数缓存删除失败（{}，旧计数最多显示到 TTL 到期，自愈）contentId={}",
                            event.changeType(), event.contentId());
                }
            }
        } catch (Exception e) {
            if (event.changeType() == CacheChangeType.REVIEW) {
                log.error("缓存失效动作本身抛出异常（REVIEW）contentId={}", event.contentId(), e);
            } else {
                log.warn("缓存失效动作本身抛出异常（{}）contentId={}",
                        event.changeType(), event.contentId(), e);
            }
        }
    }
}
