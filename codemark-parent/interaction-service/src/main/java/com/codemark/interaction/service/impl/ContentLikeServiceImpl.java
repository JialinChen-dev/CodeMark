package com.codemark.interaction.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.feign.LikeContextVO;
import com.codemark.common.messaging.KafkaTopics;
import com.codemark.common.messaging.LikeEvent;
import com.codemark.common.result.Result;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.dto.LikeResultVO;
import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.mapper.ContentLikeMapper;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.ContentLikeService;
import com.codemark.interaction.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 点赞实现（Day21 L1；Day33 增加可开关的异步计数旁路）。
 *
 * <p>三层防线，各管一件事（ADR-018 决策 B）：前置查询只是性能优化；
 * 唯一索引 {@code uk_content_user(content_id, user_id)} 是唯一正确性来源；
 * 捕获 1062 之后<b>绝不能再改计数</b>，因为插行成功的那个请求已经加过了。</p>
 *
 * <p>Day33 只加一层分支：开关关闭时行为与今天完全一致；打开时只做
 * 「门禁 → 落点赞行 → 发事件」，不再同步改 {@code content.like_count}。
 * <b>计数事件发布失败不回退同步加计数</b> —— 计数不幂等，
 * 「同步加一次 + 消息后来又到」会永久多加。少计数靠对账补（无阈值修复）。</p>
 */
@Service
public class ContentLikeServiceImpl extends ServiceImpl<ContentLikeMapper, ContentLike>
        implements ContentLikeService {

    private static final Logger log = LoggerFactory.getLogger(ContentLikeServiceImpl.class);

    private final ContentFeignClient contentFeignClient;
    private final NotificationService notificationService;
    private final KafkaPublishProperties kafkaProperties;
    private final KafkaEventPublisher eventPublisher;

    public ContentLikeServiceImpl(ContentFeignClient contentFeignClient,
                                  NotificationService notificationService,
                                  KafkaPublishProperties kafkaProperties,
                                  KafkaEventPublisher eventPublisher) {
        this.contentFeignClient = contentFeignClient;
        this.notificationService = notificationService;
        this.kafkaProperties = kafkaProperties;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public LikeResultVO like(Long contentId, Long userId) {
        if (isLiked(contentId, userId)) {
            // 已经点过：不插入、不改计数，只把当前计数读回来
            return new LikeResultVO(true, knownLikeCount(contentId));
        }
        return kafkaProperties.isEnabled()
                ? likeAsync(contentId, userId)
                : likeSync(contentId, userId);
    }

    /** Day21 原路径，一行不改：门禁 + 计数 + 同步通知 */
    private LikeResultVO likeSync(Long contentId, Long userId) {
        if (!insertLikeRow(contentId, userId)) {
            // 并发窗口：另一个请求刚插进去、并且已经加过计数了
            return new LikeResultVO(true, readLikeCount(contentId));
        }
        ContentLikeOutcomeVO outcome = countOnce(contentId, userId);
        notifyAuthor(outcome == null ? null : outcome.getAuthorId(), contentId, userId);
        return new LikeResultVO(true, outcome.getLikeCount());
    }

    /**
     * Day33 异步路径：门禁前移，落行后只发事件。
     *
     * <p>门禁先于 insert：被 2001/2002 拒绝的点赞不会留下「已点赞但没计数」的脏行，
     * 所以这里不需要 {@code compensateRejectedLike}。</p>
     */
    private LikeResultVO likeAsync(Long contentId, Long userId) {
        LikeContextVO ctx = readContext(contentId);
        if (!insertLikeRow(contentId, userId)) {
            return new LikeResultVO(true, ctx.getLikeCount());
        }
        publishLikeEvent(contentId, userId, 1);
        notifyAuthor(ctx.getAuthorId(), contentId, userId);
        return new LikeResultVO(true, ctx.getLikeCount());
    }

    @Override
    public LikeResultVO unlike(Long contentId, Long userId) {
        if (!removeLikeRow(contentId, userId)) {
            return new LikeResultVO(false, knownLikeCount(contentId));
        }
        if (kafkaProperties.isEnabled()) {
            publishLikeEvent(contentId, userId, -1);
            return new LikeResultVO(false, readLiveLikeCount(contentId));
        }
        return new LikeResultVO(false, decreaseLikeCount(contentId));
    }

    /**
     * 计数事件发布失败只记 error，<b>不回退同步加计数</b>：
     * 计数不幂等，一次同步加 + 一条可能已进 broker 的事件 = 永久多加。
     */
    private void publishLikeEvent(Long contentId, Long userId, int delta) {
        try {
            LikeEvent event = new LikeEvent(IdWorker.getId(), contentId, userId, delta,
                    System.currentTimeMillis(), LikeEvent.CURRENT_VERSION);
            eventPublisher.publish(KafkaTopics.TOPIC_LIKE, String.valueOf(contentId), event);
        } catch (RuntimeException e) {
            log.error("[like] 计数事件发布失败，保留点赞行并交给对账：contentId={} userId={}",
                    contentId, userId, e);
        }
    }

    /** 真正的首次点赞：内容侧做门禁与计数。被门禁否掉时要撤掉刚插入的行。 */
    private ContentLikeOutcomeVO countOnce(Long contentId, Long userId) {
        try {
            return unwrap(contentFeignClient.like(contentId));
        } catch (BusinessException e) {
            compensateRejectedLike(contentId, userId, e);
            throw e;
        }
    }

    /**
     * 计数成功后再发通知：计数没成就说明门禁否掉了这次点赞，不该发「有人赞了你」。
     * 通知是旁路，发不出去只 warn —— 点赞已经落库，不能反过来变 500。
     */
    private void notifyAuthor(Long authorId, Long contentId, Long userId) {
        if (authorId == null) {
            return;
        }
        try {
            notificationService.notifyLike(authorId, userId, contentId);
        } catch (Exception e) {
            log.warn("点赞通知发送失败（不影响点赞本身）：contentId={} err={}", contentId, e.getMessage());
        }
    }

    /**
     * 被门禁否掉的点赞要撤掉刚插入的行，否则留下「已点赞但计数没涨」的脏行。
     * 只有明确的不可见/不存在才删。
     */
    private void compensateRejectedLike(Long contentId, Long userId, BusinessException cause) {
        if (cause.getCode() != ErrorCode.CONTENT_NOT_FOUND.getCode()
                && cause.getCode() != ErrorCode.CONTENT_FORBIDDEN.getCode()) {
            return;
        }
        try {
            removeLikeRow(contentId, userId);
        } catch (Exception e) {
            log.error("点赞行补偿删除失败，可能留下未计数入选的幻影行：contentId={} userId={}",
                    contentId, userId, e);
        }
    }

    @Override
    public boolean isLiked(Long contentId, Long userId) {
        return countLikeRow(contentId, userId) > 0;
    }

    /**
     * 批量查已点赞的 contentId 子集（content-service 填详情 liked 用）。
     *
     * <p>空入参短路：{@code IN ()} 是 SQL 语法错误而非「没命中」。</p>
     */
    @Override
    public List<Long> listLikedContentIds(Long userId, List<Long> contentIds) {
        if (userId == null || contentIds == null || contentIds.isEmpty()) {
            return List.of();
        }
        List<Long> liked = baseMapper.selectLikedContentIds(userId, contentIds);
        return liked == null ? List.of() : liked;
    }

    /**
     * 批量点赞真值（Day33 对账）：每个入参都返回一项，没有点赞行的补 0。
     *
     * <p>「缺失 key」不能被当成 0 —— 缺失说明对端不完整，那一轮对账就不可信。
     * 所以这里主动补齐，让调用方拿到的是完整列表。</p>
     */
    @Override
    public List<com.codemark.common.feign.ContentIdCountVO> countLikes(List<Long> contentIds) {
        if (contentIds == null || contentIds.isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, Integer> counts = new java.util.HashMap<>();
        List<com.codemark.common.feign.ContentIdCountVO> rows = baseMapper.countByContentIds(contentIds);
        if (rows != null) {
            for (com.codemark.common.feign.ContentIdCountVO row : rows) {
                counts.put(row.getContentId(), row.getCount());
            }
        }
        List<com.codemark.common.feign.ContentIdCountVO> result = new java.util.ArrayList<>(contentIds.size());
        for (Long contentId : contentIds) {
            com.codemark.common.feign.ContentIdCountVO vo = new com.codemark.common.feign.ContentIdCountVO();
            vo.setContentId(contentId);
            vo.setCount(counts.getOrDefault(contentId, 0));
            result.add(vo);
        }
        return result;
    }

    /**
     * 插入点赞行。返回 {@code false} 表示撞了唯一索引，即并发下已有别的请求插成功。
     *
     * <p>只 catch {@link DuplicateKeyException}，不 catch Exception。</p>
     */
    private boolean insertLikeRow(Long contentId, Long userId) {
        ContentLike row = new ContentLike();
        row.setContentId(contentId);
        row.setUserId(userId);
        try {
            baseMapper.insert(row);
            return true;
        } catch (DuplicateKeyException alreadyLikedByConcurrentRequest) {
            return false;
        }
    }

    /** 影响行数才是「本次是否真的删掉了」的真相，比先查再删可靠 */
    private boolean removeLikeRow(Long contentId, Long userId) {
        return baseMapper.delete(
                new LambdaQueryWrapper<ContentLike>()
                        .eq(ContentLike::getContentId, contentId)
                        .eq(ContentLike::getUserId, userId)) > 0;
    }

    private long countLikeRow(Long contentId, Long userId) {
        return baseMapper.selectCount(
                new LambdaQueryWrapper<ContentLike>()
                        .eq(ContentLike::getContentId, contentId)
                        .eq(ContentLike::getUserId, userId));
    }

    private int decreaseLikeCount(Long contentId) {
        return unwrap(contentFeignClient.subLikeCount(contentId));
    }

    private int readLikeCount(Long contentId) {
        return unwrap(contentFeignClient.getLikeCount(contentId));
    }

    private int readLiveLikeCount(Long contentId) {
        return unwrap(contentFeignClient.getLiveLikeCount(contentId));
    }

    /** 开关打开时读「实时计数」，关闭时读 Day21 的原端点：默认路径必须零变化 */
    private int knownLikeCount(Long contentId) {
        return kafkaProperties.isEnabled() ? readLiveLikeCount(contentId) : readLikeCount(contentId);
    }

    /**
     * 门禁上下文。2001/2002 原样抛；其他异常按下游不可用处理（沿用 unwrap 策略）。
     */
    private LikeContextVO readContext(Long contentId) {
        LikeContextVO ctx = unwrap(contentFeignClient.likeContext(contentId));
        if (ctx == null) {
            throw new BusinessException(ErrorCode.DOWNSTREAM_UNAVAILABLE);
        }
        return ctx;
    }

    /**
     * 服务间调用不会抛异常，只会把失败装进 Result 的 code 里。
     */
    private <T> T unwrap(Result<T> result) {
        if (result.isSuccess()) {
            return result.getData();
        }
        ErrorCode errorCode = ErrorCode.of(result.getCode() == null ? -1 : result.getCode());
        if (errorCode == null) {
            throw new BusinessException(ErrorCode.DOWNSTREAM_UNAVAILABLE, result.getMsg());
        }
        throw new BusinessException(errorCode);
    }
}
