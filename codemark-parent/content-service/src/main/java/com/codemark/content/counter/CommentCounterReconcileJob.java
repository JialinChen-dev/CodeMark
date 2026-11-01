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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 评论计数对账（Day33 通道 C）。
 *
 * <p>真相源是 interaction-service 的 {@code COUNT(root)}，只数根评论。
 * 与点赞对账一样<b>不设阈值</b>：{@code diff = 1} 也修 —— 评论计数本来就小，
 * 阈值会让「少计一次」永远看不见。</p>
 *
 * <p>修 DB 用 {@code <>} 条件；改了才发 {@link ContentChangedEvent} 清缓存。</p>
 */
@Component
public class CommentCounterReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(CommentCounterReconcileJob.class);
    private static final String LOCK_KEY = "codemark:{counter}:comment:reconcile-lock";

    private final ContentMapper contentMapper;
    private final InteractionFeignClient interactionFeignClient;
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final int sampleSize;
    private final String instanceId = UUID.randomUUID().toString();

    public CommentCounterReconcileJob(ContentMapper contentMapper,
            InteractionFeignClient interactionFeignClient,
            StringRedisTemplate redisTemplate,
            ApplicationEventPublisher eventPublisher,
            @Value("${codemark.counter.comment.sample-size:50}") int sampleSize) {
        this.contentMapper = contentMapper;
        this.interactionFeignClient = interactionFeignClient;
        this.redisTemplate = redisTemplate;
        this.eventPublisher = eventPublisher;
        this.sampleSize = sampleSize;
    }

    @Scheduled(initialDelayString = "${codemark.counter.comment.reconcile-initial-delay-ms:300000}",
            fixedDelayString = "${codemark.counter.comment.reconcile-interval-ms:300000}")
    public void reconcile() {
        reconcileOnce();
    }

    public int reconcileOnce() {
        if (!acquireLock()) {
            return 0;
        }
        List<Long> sample = contentMapper.selectActiveIds(sampleSize);
        if (sample == null || sample.isEmpty()) {
            return 0;
        }

        Map<Long, Integer> truth;
        try {
            Result<List<ContentIdCountVO>> result =
                    interactionFeignClient.countComments(new ArrayList<>(sample));
            if (result == null || !result.isSuccess() || result.getData() == null) {
                log.warn("[comment-counter] 真相源不可用，整轮不修正");
                return 0;
            }
            truth = new HashMap<>();
            for (ContentIdCountVO row : result.getData()) {
                if (row != null && row.getContentId() != null && row.getCount() != null) {
                    truth.put(row.getContentId(), row.getCount());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[comment-counter] 真相源调用失败，整轮不修正：{}", e.toString());
            return 0;
        }

        int repaired = 0;
        for (Long contentId : sample) {
            Integer real = truth.get(contentId);
            if (real == null) {
                continue;
            }
            Integer db = contentMapper.selectCommentCount(contentId);
            if (db == null || db.intValue() == real) {
                continue;
            }
            if (contentMapper.updateCommentCountIfChanged(contentId, real) > 0) {
                eventPublisher.publishEvent(
                        new ContentChangedEvent(contentId, CacheChangeType.COMMENT_COUNT));
                log.warn("[comment-counter] 漂移已修正 contentId={} real={} db={} diff={}",
                        contentId, real, db, Math.abs(real - db));
                repaired++;
            }
        }
        return repaired;
    }

    private boolean acquireLock() {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(LOCK_KEY, instanceId, Duration.ofMinutes(5));
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException e) {
            log.warn("[comment-counter] 对账锁获取失败，本轮跳过：{}", e.toString());
            return false;
        }
    }
}
