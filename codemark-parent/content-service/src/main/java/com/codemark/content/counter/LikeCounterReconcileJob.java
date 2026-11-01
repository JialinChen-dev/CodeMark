package com.codemark.content.counter;

import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.common.feign.ContentIdCountVO;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.result.Result;
import com.codemark.content.mapper.ContentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 点赞计数对账（Day33 通道 A 的兜底）。
 *
 * <p><b>不设阈值</b>：任何 {@code diff > 0} 都修。阈值一旦可配，就会变成
 * 「把兜底关掉」的开关，而它关掉的正是唯一能修正少计/多计的通路。</p>
 *
 * <p>三条「查不到 ≠ 0」：Feign 失败整轮放弃；真相列表里没有这个 id 就跳过；
 * DB 查不到（内容已删）也跳过。</p>
 *
 * <p>抽样 = 全部 cold field + 活跃头部内容：cold 是 Redis 重启后已知不可信的，
 * 必须优先修；冷内容两边都是 0，抽它等于白干。</p>
 */
@Component
public class LikeCounterReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(LikeCounterReconcileJob.class);
    private static final String LOCK_KEY = "codemark:{counter}:like:reconcile-lock";

    private final ContentCounterService counterService;
    private final ContentMapper contentMapper;
    private final InteractionFeignClient interactionFeignClient;
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final int sampleSize;
    private final String instanceId = UUID.randomUUID().toString();

    public LikeCounterReconcileJob(ContentCounterService counterService,
            ContentMapper contentMapper,
            InteractionFeignClient interactionFeignClient,
            StringRedisTemplate redisTemplate,
            ApplicationEventPublisher eventPublisher,
            @Value("${codemark.counter.like.sample-size:50}") int sampleSize) {
        this.counterService = counterService;
        this.contentMapper = contentMapper;
        this.interactionFeignClient = interactionFeignClient;
        this.redisTemplate = redisTemplate;
        this.eventPublisher = eventPublisher;
        this.sampleSize = sampleSize;
    }

    @Scheduled(initialDelayString = "${codemark.counter.like.reconcile-initial-delay-ms:300000}",
            fixedDelayString = "${codemark.counter.like.reconcile-interval-ms:300000}")
    public void reconcile() {
        reconcileOnce();
    }

    /**
     * 可手动调用的一轮对账。
     *
     * @return 修正的条目数；抢不到锁或真相源不可用时返回 0
     */
    public int reconcileOnce() {
        if (!acquireLock()) {
            log.debug("[like-counter] 另一个实例正在对账，本轮跳过");
            return 0;
        }

        Set<Long> cold;
        try {
            cold = counterService.coldIds();
        } catch (RuntimeException e) {
            log.warn("[like-counter] 读取 cold 名单失败，本轮跳过：{}", e.toString());
            return 0;
        }
        List<Long> active = contentMapper.selectActiveIds(sampleSize);
        Set<Long> sample = new LinkedHashSet<>(cold);
        if (active != null) {
            sample.addAll(active);
        }
        if (sample.isEmpty()) {
            return 0;
        }

        Map<Long, Integer> truth;
        try {
            Result<List<ContentIdCountVO>> result =
                    interactionFeignClient.countLikes(new ArrayList<>(sample));
            if (result == null || !result.isSuccess() || result.getData() == null) {
                log.warn("[like-counter] 真相源不可用，整轮不修正");
                return 0;
            }
            truth = new java.util.HashMap<>();
            for (ContentIdCountVO row : result.getData()) {
                if (row != null && row.getContentId() != null && row.getCount() != null) {
                    truth.put(row.getContentId(), row.getCount());
                }
            }
        } catch (RuntimeException e) {
            // 查不到不等于 0：整轮放弃，绝不按 0 修正
            log.warn("[like-counter] 真相源调用失败，整轮不修正：{}", e.toString());
            return 0;
        }

        int repaired = 0;
        for (Long contentId : sample) {
            Integer real = truth.get(contentId);
            if (real == null) {
                continue;
            }
            Integer db = contentMapper.selectLikeCount(contentId);
            if (db == null) {
                continue;
            }
            Integer redisValue = safeRedisCount(contentId);
            boolean isCold = cold.contains(contentId);

            if (!isCold && redisValue != null && redisValue.intValue() == real
                    && db.intValue() == real) {
                continue;
            }

            if (db.intValue() != real) {
                if (contentMapper.updateLikeCountIfChanged(contentId, real) > 0) {
                    eventPublisher.publishEvent(
                            new ContentChangedEvent(contentId, CacheChangeType.LIKE_COUNT));
                }
            }
            counterService.repair(contentId, real);
            log.warn("[like-counter] 漂移已修正 contentId={} real={} redis={} db={} cold={}",
                    contentId, real, redisValue, db, isCold);
            repaired++;
        }
        return repaired;
    }

    private Integer safeRedisCount(Long contentId) {
        try {
            return counterService.countOf(contentId);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean acquireLock() {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(LOCK_KEY, instanceId, Duration.ofMinutes(5));
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException e) {
            log.warn("[like-counter] 对账锁获取失败，本轮跳过：{}", e.toString());
            return false;
        }
    }
}
