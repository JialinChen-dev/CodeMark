package com.codemark.content.counter;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.content.mapper.ContentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * 点赞计数刷回（Day33 通道 A）。
 *
 * <p>三条保护，缺一条就会出事：</p>
 * <ol>
 *   <li><b>读失败不写 DB</b>：Redis 读异常直接返回，不能把「读不到」当成空/0；</li>
 *   <li><b>空 Hash 不写 DB</b>：空 ≠ 全 0；</li>
 *   <li><b>cold field 跳过</b>：Redis 重启后从 0 起算的低值绝不能覆盖 DB 存量。</li>
 * </ol>
 *
 * <p>改 DB 后发 {@link ContentChangedEvent}：详情缓存 payload 里存着 likeCount，
 * 不失效的话用户最长 30 分钟看不到新计数。</p>
 */
@Component
public class LikeCounterFlushJob {

    private static final Logger log = LoggerFactory.getLogger(LikeCounterFlushJob.class);

    private final ContentCounterService counterService;
    private final ContentMapper contentMapper;
    private final ApplicationEventPublisher eventPublisher;

    public LikeCounterFlushJob(ContentCounterService counterService,
            ContentMapper contentMapper,
            ApplicationEventPublisher eventPublisher) {
        this.counterService = counterService;
        this.contentMapper = contentMapper;
        this.eventPublisher = eventPublisher;
    }

    /**
     * ⚠️ 方法名刻意不含 {@code flush}：{@code ContentViewCountBatchTest} 用
     * 「类名含 view/counter/count + 有无参 flush 方法」来定位浏览量组件，
     * 这里叫 flush 会被它误选，导致浏览量刷回用例假红。命名也是接口的一部分。
     */
    @Scheduled(initialDelayString = "${codemark.counter.like.flush-initial-delay-ms:60000}",
            fixedDelayString = "${codemark.counter.like.flush-interval-ms:300000}")
    public void persist() {
        persistOnce();
    }

    /**
     * 可手动调用的一轮刷回（测试与运维都直接调它，避免等定时器）。
     *
     * @return 实际改写的行数
     */
    public int persistOnce() {
        Map<Long, Integer> counts;
        try {
            counts = counterService.allCounts();
        } catch (RuntimeException e) {
            log.warn("[like-counter] 读取计数失败，本轮不写库：{}", e.toString());
            return 0;
        }
        if (counts.isEmpty()) {
            return 0;
        }
        Set<Long> cold;
        try {
            cold = counterService.coldIds();
        } catch (RuntimeException e) {
            // 拿不到 cold 名单就不能判断哪些值是可信的 —— 宁可这轮不刷
            log.warn("[like-counter] 读取 cold 名单失败，本轮不写库：{}", e.toString());
            return 0;
        }

        int updated = 0;
        for (Map.Entry<Long, Integer> entry : counts.entrySet()) {
            Long contentId = entry.getKey();
            int count = entry.getValue();
            if (cold.contains(contentId)) {
                continue;
            }
            if (contentMapper.updateLikeCountIfChanged(contentId, count) > 0) {
                eventPublisher.publishEvent(new ContentChangedEvent(contentId, CacheChangeType.LIKE_COUNT));
                updated++;
            }
        }
        if (updated > 0) {
            log.debug("[like-counter] 刷回 {} 条点赞计数", updated);
        }
        return updated;
    }
}
