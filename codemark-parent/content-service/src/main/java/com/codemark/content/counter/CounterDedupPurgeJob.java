package com.codemark.content.counter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 判重 ZSet 的窗口清理（Day33）。
 *
 * <p>窗口必须大于消费者最长停摆时间：停摆超过窗口后重投的消息会被当成新事件再次计数。
 * 这是接受的代价（对账兜底），但窗口不能随手调小。</p>
 */
@Component
public class CounterDedupPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(CounterDedupPurgeJob.class);

    private final ContentCounterService counterService;
    private final long retentionMs;

    public CounterDedupPurgeJob(ContentCounterService counterService,
            @Value("${codemark.counter.like.dedup-retention-ms:86400000}") long retentionMs) {
        this.counterService = counterService;
        this.retentionMs = retentionMs;
    }

    @Scheduled(initialDelayString = "${codemark.counter.like.dedup-initial-delay-ms:600000}",
            fixedDelayString = "${codemark.counter.like.dedup-interval-ms:600000}")
    public void purge() {
        long before = System.currentTimeMillis() - retentionMs;
        long removed = counterService.purgeProcessed(before);
        if (removed > 0) {
            log.debug("[like-counter] 清理判重记录 {} 条（before={}）", removed, before);
        }
    }
}
