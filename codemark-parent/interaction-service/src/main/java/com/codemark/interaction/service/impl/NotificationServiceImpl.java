package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.messaging.KafkaTopics;
import com.codemark.common.messaging.NotificationEvent;
import com.codemark.common.notify.NotificationType;
import com.codemark.common.result.PageVO;
import com.codemark.interaction.config.KafkaPublishProperties;
import com.codemark.interaction.dto.NotificationVO;
import com.codemark.interaction.entity.Notification;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.mapper.NotificationMapper;
import com.codemark.interaction.messaging.KafkaEventPublisher;
import com.codemark.interaction.service.NotificationService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 系统通知实现（Day23 L1）。
 */
@Service
public class NotificationServiceImpl extends ServiceImpl<NotificationMapper, Notification>
        implements NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationServiceImpl.class);

    /** 通知类型：1 点赞 2 评论 3 系统 */
    private static final byte TYPE_LIKE = 1;
    private static final byte TYPE_COMMENT = 2;
    private static final byte TYPE_SYSTEM = 3;

    /**
     * 「没发出去」的返回值：被过滤（自己操作自己 / 无接收人）或已存在。
     *
     * <p>
     * 用 0 而不是 null：通知 id 是雪花 ID（19 位正数），
     * 0 永远不会与真实 id 冲突 —— 与 {@link #NO_RELATION} 同一个理由。
     * </p>
     *
     * <p>
     * ⚠️ 刻意<b>不区分</b>「被过滤」与「已存在」：
     * 调用方（content-service 审核）拿到这两种情况的处理方式完全相同 ——
     * 都不打断流程。所以细分它们只会让调用方多写一个用不上的分支。
     * </p>
     */
    private static final long NOT_SENT = 0L;

    /** 未读/已读（DDL 是 TINYINT NOT NULL DEFAULT 0，不用 NULL） */
    private static final byte UNREAD = 0;

    /**
     * 「无关联业务」的哨兵值。{@code related_id} 已从可空改为 NOT NULL DEFAULT 0
     * ——原因同 actor_id：MySQL 唯一索引不认为两个 NULL 互为重复。
     */
    private static final long NO_RELATION = 0L;

    /** 「已存在（幂等跳过）」的返回值，与 {@link #NOT_SENT} 同值 */
    private static final long ALREADY_EXISTS = 0L;

    /**
     * 评论摘要的最大长度。
     *
     * <p>
     * 算出来的：{@code content} 列是 varchar(255)，
     * 加上「有人评论了你的内容：」这个前缀（约 30 字符），
     * 摘要留 200 字最宽裕，留多了反而把整条通知撑成一屏文字。
     * </p>
     */
    private static final int PREVIEW_MAX = 200;

    private final NotificationAssembler notificationAssembler;
    private final ContentCommentMapper commentMapper;
    private final KafkaPublishProperties kafkaProperties;
    private final KafkaEventPublisher eventPublisher;

    public NotificationServiceImpl(NotificationAssembler notificationAssembler,
            ContentCommentMapper commentMapper,
            KafkaPublishProperties kafkaProperties,
            KafkaEventPublisher eventPublisher) {
        this.notificationAssembler = notificationAssembler;
        this.commentMapper = commentMapper;
        this.kafkaProperties = kafkaProperties;
        this.eventPublisher = eventPublisher;
    }

    // ======================================================================
    // 发通知（3.9 后的副作用说明）
    // ======================================================================

    @Override
    public void notifyLike(Long receiverId, Long actorId, Long contentId) {
        dispatch(receiverId, actorId, TYPE_LIKE, contentId, NO_RELATION, "赞了你的内容");
    }

    /**
     * 发评论通知（幂等）。
     *
     * <h3>⚠️ {@code relatedId} 必须是 contentId，不能是 commentId</h3>
     * <p>
     * 契约 3.9 写明 {@code relatedId} 是「<b>前端跳转的依据</b>（点通知跳对应内容）」，
     * 而前端 {@code NotificationsView} 确实拿它当 {@code contentId} 拼路由。
     * 填 commentId 会让用户点通知跳到一个打不开的地址 ——
     * <b>通知发出去了，但点进去是 404</b>，比不发通知更让人困惑。
     * </p>
     *
     * <p>
     * 代价是去重粒度变粗：唯一索引
     * {@code (receiver_id, type, related_id, actor_id)} 会把
     * 「同一个人对同一条内容的多条评论」压成一条。
     * 之所以能接受，是因为<b>文案里带了评论摘要</b> ——
     * 去重键相同而文案不同的情况由唯一索引处理不了，
     * 所以这里在入库前用「文案是否相同」补一道判重，
     * 让「同一个人连发两条一模一样的评论」不至于刷屏，
     * 而「说了不同的话」仍然各有一条通知。
     * </p>
     */
    @Override
    public void notifyComment(Long receiverId, Long actorId, Long contentId, Long commentId) {
        // bizSubId = commentId：去重粒度落在「哪条评论」上，而不是「哪条内容」上
        // ⚠️ preview 必须在**发布前**执行：事件里带最终文案，消费端不再查评论表（评论被删后文案不变）
        dispatch(receiverId, actorId, TYPE_COMMENT, contentId,
                commentId == null ? NO_RELATION : commentId,
                "评论了你的内容：" + preview(commentId));
    }

    /**
     * 评论摘要：从库里取这条评论的正文，截断到能放进 255 字文案的长度。
     *
     * <p>
     * ⚠️ 取不到就返回固定文案，<b>不返回 null 也不抛</b>：
     * 通知文案为空会让通知中心出现一条什么都没有的条目，
     * 而 {@code content} 是 NOT NULL 列，写 null 会直接抛 SQL 异常。
     * </p>
     */
    private String preview(Long commentId) {
        if (commentId == null) {
            return "（内容不可见）";
        }
        try {
            var row = commentMapper.selectById(commentId);
            String text = row == null ? null : row.getContent();
            if (text == null || text.isBlank()) {
                return "（内容不可见）";
            }
            String trimmed = text.strip();
            return trimmed.length() <= PREVIEW_MAX ? trimmed : trimmed.substring(0, PREVIEW_MAX) + "…";
        } catch (Exception e) {
            log.debug("取评论摘要失败，用兜底文案：commentId={} err={}", commentId, e.getMessage());
            return "（内容不可见）";
        }
    }

    /**
     * 发系统通知。没有触发者，所以 actorId / relatedId 都是哨兵值 0。
     *
     * <p>
     * 0 永远不会与真实用户 id 冲突吗？会 —— 用户表雪花 ID 是 19 位正数，
     * 不可能是 0。所以 0 作为哨兵是安全的。
     * </p>
     */
    @Override
    public void notifySystem(Long receiverId, String content) {
        writeNotification(receiverId, NotificationAssembler.SENTINEL_ACTOR, TYPE_SYSTEM, NO_RELATION,
                NO_RELATION, content);
    }

    /**
     * 通用发通知（跨服务用）。
     *
     * <p>
     * ⚠️ {@code type} 在这里做<b>校验</b>而其他三个方法不校验：
     * 它们用的是本类的私有常量，天然合法；而这个方法的 type 来自
     * 另一个服务的 HTTP 参数，不校验就等于
     * 「往库里写一个谁都不认识的 type」—— 那种通知在通知中心里既不显示也不报错。
     * </p>
     */
    @Override
    public Long notify(Long receiverId, Long actorId, Integer type, Long relatedId, String content) {
        if (!NotificationType.isKnown(type)) {
            // 抛 4002 而不是静默丢：对调用方来说「我传的 type 是错的」是可修的，
            // 而「静默丢了一条通知」不可修 —— 它会永远没人知道。
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "通知类型只能是 " + NotificationType.LIKE + "-" + NotificationType.REVIEW);
        }
        return writeNotification(receiverId, actorId, type.byteValue(), relatedId, NO_RELATION, content);
    }

    /**
     * 同步 / 异步的唯一分叉点（Day33）。
     *
     * <p>开关关闭：原同步落库，行为零变化。
     * 开关打开：只发 {@link NotificationEvent}，把落库移出请求线程。</p>
     *
     * <p><b>发布失败回退同步写</b>：通知写被 5 列唯一索引保护、重复无害，
     * 所以回退是安全的；这与点赞计数「绝不回退」正好相反，两者不能统一。</p>
     */
    private Long dispatch(Long receiverId, Long actorId, int type, Long relatedId,
                          Long bizSubId, String content) {
        // 过滤 1 在发布前也要跑：不给「自己赞自己」发一条没人要的消息
        if (receiverId == null || receiverId.equals(actorId)) {
            return NOT_SENT;
        }
        if (!kafkaProperties.isEnabled()) {
            return writeNotification(receiverId, actorId, type, relatedId, bizSubId, content);
        }
        try {
            NotificationEvent event = new NotificationEvent(IdWorker.getId(), receiverId, actorId,
                    type, relatedId, bizSubId, content, System.currentTimeMillis(),
                    NotificationEvent.CURRENT_VERSION);
            eventPublisher.publish(KafkaTopics.TOPIC_NOTIFICATION, String.valueOf(receiverId), event);
            // 已入队；真正的 id 在消费后才产生，调用方本来也不用它
            return NOT_SENT;
        } catch (RuntimeException publishFailure) {
            log.warn("[notification] 发布失败，回退同步写：receiver={} type={} related={}",
                    receiverId, type, relatedId, publishFailure);
            return writeNotification(receiverId, actorId, type, relatedId, bizSubId, content);
        }
    }

    /**
     * 唯一的发通知出口。三道过滤 + 一次幂等插入，全部在这里。
     *

     *
     * <p>
     * ⚠️ <b>去重是正常路径，不是错误</b>。捕获 1062 后只 {@code log.debug}，
     * 绝不外抛 —— 外抛会让"点赞 → 取消 → 再点赞"的用户看到报错。
     * </p>
     *
     * @param relatedId 关联业务 ID（前端跳转依据）；系统通知传 {@link #NO_RELATION}
     * @param bizSubId  同一关联下的具体记录 ID（评论通知=评论 ID），其余类型传 {@link #NO_RELATION}
     */
    @Override
    public Long writeNotification(Long receiverId, Long actorId, int type, Long relatedId,
                        Long bizSubId, String content) {
        // 过滤 1：没有接收人（内容作者已注销等）或自己操作自己，都不通知。
        // 合成一个卫语句：receiverId 为 null 时 equals 会 NPE，短路顺带把它挡住了。
        if (receiverId == null || receiverId.equals(actorId)) {
            // 用户点赞自己内容后收到通知，是最常见也最招人烦的 bug。
            // 业务规定如此，不是优化。
            //
            // ⚠️ 返回 0 而非报错：调用方（content-service 的审核）无法区分
            // 「这是自己操作自己」与「失败了」，而对它来说这两种情况
            // 都不该打断审核流程 —— 所以 0 既是「没发出去」也是「不需要发」。
            return NOT_SENT;
        }

        // 过滤 2：同一接收人 + 同一类型 + 同一关联 + 同一触发者 + **同一文案** 已通知过。
        //
        // ⚠️ 唯一索引（5 列，含 bizSubId）已经能区分不同的评论，所以本查询的职责
        // **只剩下**「压住文案一模一样的重复」—— 同一个人用完全相同的话连发，不该刷屏。
        //
        // ⚠️ 这是应用层前置查询，**不保证正确性**：并发下两个请求可能都查不到、
        // 都往下走。所以它只是「减少无谓冲突」，真正的唯一性仍靠索引兜底
        // （下面 catch DuplicateKeyException 才是正确性来源）。
        if (alreadyNotifiedWithSameText(receiverId, type, relatedId, actorId, content)) {
            return ALREADY_EXISTS;
        }

        Notification n = new Notification();
        n.setReceiverId(receiverId);
        n.setActorId(actorId == null ? NotificationAssembler.SENTINEL_ACTOR : actorId);
        n.setType((byte) type);
        n.setRelatedId(relatedId == null ? NO_RELATION : relatedId);
        n.setBizSubId(bizSubId == null ? NO_RELATION : bizSubId);
        n.setContent(content);
        n.setIsRead(UNREAD);

        try {
            baseMapper.insert(n);
            return n.getId();
        } catch (DuplicateKeyException e) {
            // ← 唯一索引 uk_receiver_type_biz_actor 是唯一正确性来源（5 列，含 bizSubId）。
            // 上面那道前置查询只减少无谓冲突，它拦不住的重复最终都落到这一刻；
            // 冲突就意味着「这件事通知过了」，是正常路径不是错误。
            //
            // ⚠️ 绝对不要外抛：用户「点赞 → 取消 → 再点赞」会看到报错，
            // 而这在业务上完全合法。契约 3.11 第 6 条明确要求去重。
            //
            // ⚠️ 只 catch DuplicateKeyException，不 catch Exception：
            // 连接池耗尽、SQL 语法错必须外抛，吞了就变成
            // 「点赞成功但没通知」且无迹可寻。
            log.debug("通知已存在，跳过：receiver={} type={} related={} actor={}",
                    receiverId, type, relatedId, actorId);
            // 重复也返回 0：调用方拿到「0」与「已存在」是同一件事 ——
            // 通知确实只有一条，且那条不是本次调用创建的。
            return ALREADY_EXISTS;
        }
    }

    /**
     * 「同一人对同一关联对象说过同样的话」是否已通知过。
     * 只对<b>内容为非空</b>的通知生效：系统通知没有 content 语义，
     * 而且它本来就不该被这条规则过滤（每次审核都是独立事件）。
     * 查不到 / 查失败都返回 false（继续发）——
     * 前置查询失败时选择「宁可多一条通知，也不要静默不通知」：
     * 多一条是噪音，漏一条是功能坏了，后者严重得多。
     */
    private boolean alreadyNotifiedWithSameText(Long receiverId, int type, Long relatedId,
            Long actorId, String content) {
        if (content == null || content.isBlank()) {
            return false;
        }
        try {
            return baseMapper.countSameTextNotification(receiverId, (byte) type, relatedId, actorId,
                    content) > 0;
        } catch (Exception e) {
            log.debug("通知判重查询失败，按未通知处理：receiver={} err={}", receiverId, e.getMessage());
            return false;
        }
    }

    // ======================================================================
    // 3.10 未读数
    // ======================================================================

    @Override
    public long unreadCount(Long receiverId) {
        return baseMapper.countUnread(receiverId);
    }

    // ======================================================================
    // 3.9 列表
    // ======================================================================

    @Override
    public PageVO<NotificationVO> list(Long receiverId, Integer isRead, Integer type,
            Long page, Long size) {
        int pageNo = (page == null || page < 1) ? 1 : page.intValue();
        int pageSize = (size == null || size < 1) ? 10 : (int) Math.min(size, 50);

        List<Notification> rows = baseMapper.selectNotifications(
                receiverId, isRead, type, (pageNo - 1) * pageSize, pageSize);
        long total = baseMapper.countNotifications(receiverId, isRead, type);

        if (rows.isEmpty()) {
            return PageVO.of(List.of(), total, pageNo, pageSize);
        }

        Map<Long, UserBriefVO> senders = notificationAssembler.byActorIds(
                rows.stream().map(Notification::getActorId).toList());

        List<NotificationVO> records = new ArrayList<>(rows.size());
        for (Notification n : rows) {
            NotificationVO vo = new NotificationVO();
            vo.setId(n.getId());
            vo.setType(n.getType() == null ? null : n.getType().intValue());
            vo.setContent(n.getContent());
            vo.setRelatedId(n.getRelatedId());
            vo.setIsRead(n.getIsRead() == null ? null : n.getIsRead().intValue());
            vo.setCreatedAt(n.getCreatedAt());
            // ⚠️ 系统通知的 sender 必须是 null，不是空对象（契约 3.11 第 2 条）。
            // map.get 返回 null 就是 null —— 这里刻意不兜占位。
            vo.setSender(senders.get(n.getActorId()));
            records.add(vo);
        }
        return PageVO.of(records, total, pageNo, pageSize);
    }

    // ======================================================================
    // 3.11 标记已读
    // ======================================================================

    @Override
    public int markRead(Long receiverId, Long notificationId) {
        // 影响 0 行 = 已读过 或 不是这条用户的通知。
        // 两种都当「无需变更」，返回当前未读数让前端校准红点（契约 3.11 第 5 条）。
        //
        // ⚠️ 幂等是硬要求：用户重复点、或前端重试，都不该看到 3007。
        baseMapper.updateReadByIdAndReceiver(notificationId, receiverId);
        return (int) baseMapper.countUnread(receiverId);
    }

    @Override
    public int markAllRead(Long receiverId) {
        baseMapper.markAllRead(receiverId);
        return (int) baseMapper.countUnread(receiverId);
    }
}
