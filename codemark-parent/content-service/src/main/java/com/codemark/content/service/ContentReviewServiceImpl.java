package com.codemark.content.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.cache.CacheChangeType;
import com.codemark.common.event.ContentChangedEvent;
import com.codemark.content.entity.Content;
import com.codemark.content.entity.ContentReviewLog;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.mapper.ContentReviewLogMapper;
import com.codemark.content.vo.ContentReviewVO;
import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.notify.NotificationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 内容审核（Day24 L1）：内容的通过 / 下架，含状态机校验、乐观锁更新、审计与作者通知。
 */
@Service
public class ContentReviewServiceImpl implements ContentReviewService {

    private static final Logger log = LoggerFactory.getLogger(ContentReviewServiceImpl.class);

    /**
     * reason 的长度上限按 <b>trim 之后</b>计算（契约 4.2 第 3 条），
     * 对应 {@code notification.content} 的 varchar(255)。
     */
    private static final int REASON_MAX_LENGTH = 255;

    private final ContentMapper contentMapper;
    private final ContentReviewLogMapper reviewLogMapper;
    private final InteractionFeignClient interactionFeignClient;

    /**
     * 事件发布器（A9）：审核成功后通知缓存失效。
     * 走字段注入而非构造参数 —— 时机测试用「三参构造 + 反射塞字段」驱动。
     */
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    public ContentReviewServiceImpl(ContentMapper contentMapper,
            ContentReviewLogMapper reviewLogMapper,
            InteractionFeignClient interactionFeignClient) {
        this.contentMapper = contentMapper;
        this.reviewLogMapper = reviewLogMapper;
        this.interactionFeignClient = interactionFeignClient;
    }

    /**
     * 审核内容（契约 4.2）。三件事必须绑在一个事务里：
     * <ol>
     * <li><b>校验 reason</b>（契约 4.2 第 2 条：<b>必须在状态变更之前</b>）。
     * 先改状态再校验，失败时会留下「状态已改但没通知作者」的半截数据，
     * 界面上完全看不出来。</li>
     * <li><b>带 {@code WHERE status = from} 的乐观锁更新</b>。</li>
     * <li><b>写审计行</b>。审计与状态变更<b>必须同事务</b> ——
     * 分两个事务会出现「状态改了但没有审计行」，事后无法解释这次改动。</li>
     * </ol>
     *
     * @param contentId  内容 id
     * @param toStatus   目标状态：1 通过 / 2 下架。<b>不允许 0</b>（契约 4.2 第 4 条）
     * @param reason     驳回原因，下架时必填（trim 后非空且 ≤255）
     * @param operatorId 操作人 id，来自可信头
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ContentReviewVO review(Long contentId, Byte toStatus, String reason, Long operatorId) {
        // ---- 第 1 步：校验参数（在任何写操作之前）----
        // 顺序很重要：先校验再改状态，否则校验失败时已经改了状态却回滚不了
        // （或者回滚了但审计行已写，两边对不上）。
        validateTargetStatus(toStatus);
        String normalizedReason = normalizeReason(toStatus, reason);

        Content current = contentMapper.selectById(contentId);
        if (current == null) {
            throw new BusinessException(ErrorCode.CONTENT_NOT_FOUND);
        }

        // ---- 第 2 步：状态机校验（纯逻辑，可穷举测试）----
        ContentStatusMachine.assertTransition(current.getStatus(), toStatus);

        // ---- 第 3 步：带乐观锁的更新 ----
        // 影响 0 行 = 有人在我读之后抢先改过 → 返回 409 而不是继续写审计
        int affected = contentMapper.updateStatus(contentId, current.getStatus(), toStatus);
        if (affected == 0) {
            throw new BusinessException(ErrorCode.CONCURRENT_MODIFICATION,
                    "内容状态已被他人修改，请刷新后重试");
        }

        // ---- 第 4 步：审计（与状态变更同事务）----
        // 为什么审计记 from 和 to 两个状态：只记目标状态就看不出「从哪来的」，
        // 而非法流转恰恰是排查的重点。出了事要能回答「谁在什么时候把什么从什么改成什么」，
        // 四个字段缺一不可。
        ContentReviewLog audit = new ContentReviewLog();
        audit.setContentId(contentId);
        audit.setFromStatus(current.getStatus());
        audit.setToStatus(toStatus);
        audit.setReason(normalizedReason);
        audit.setOperatorId(operatorId);
        reviewLogMapper.insert(audit);

        // ---- 第 4.5 步：通知缓存失效（A9/E2）----
        // 只发事件不碰 Redis：删的时机由监听器挂在事务提交之后，防旧值回填
        eventPublisher.publishEvent(new ContentChangedEvent(contentId, CacheChangeType.REVIEW));

        // ---- 第 5 步：通知作者（跨库，失败只记日志不回滚）----
        // 跨库写没有事务，反过来想：通知挂了，用户下次打开内容页依然能看到「已下架」，
        // 而如果因为通知失败把状态回滚，管理员会以为审核没成功，反复点。
        // 代价是「下架了但作者没收到通知」，靠内容状态本身兜底。
        notifyAuthor(current, toStatus, normalizedReason, operatorId);

        // ⚠️ 返回 VO 而不是 current，也不是 new 一个只填两字段的 Content。
        // 理由见 ContentReviewService#review 的 @implSpec。
        return new ContentReviewVO(contentId, toStatus);
    }

    /**
     * 目标状态只允许 1 / 2。
     *
     * <p>
     * 不允许 0（改回待审）：那会让审计记录失去意义 ——
     * 「待审 → 发布 → 待审」的记录看起来像系统状态抖动，而不是人的操作。
     * </p>
     */
    private void validateTargetStatus(Byte toStatus) {
        if (toStatus == null
                || (toStatus != ContentStatusMachine.PUBLISHED && toStatus != ContentStatusMachine.OFF_SHELF)) {
            throw new BusinessException(ErrorCode.CONTENT_STATE_NOT_ALLOWED,
                    "审核目标状态只能是 1（通过）或 2（下架）");
        }
    }

    /**
     * 下架必须给理由，且长度按 trim 之后算。
     *
     * <p>
     * 纯空白算「没给」：用户以为填了，其实写进去的是空格，
     * 作者收到一条空理由的通知，比不通知更糟。
     * </p>
     */
    private String normalizeReason(Byte toStatus, String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (isOffShelf(toStatus)) {
            if (trimmed.isEmpty()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "下架必须填写理由");
            }
            if (trimmed.length() > REASON_MAX_LENGTH) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "理由不能超过 " + REASON_MAX_LENGTH + " 个字符");
            }
            return trimmed;
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 目标状态是不是「下架」。
     *
     * <p>
     * 抽出来是因为这个判断在三个地方出现（校验目标状态、reason 是否必填、通知文案分支），
     * 三处写 {@code toStatus == ContentStatusMachine.OFF_SHELF} 时
     * {@code Byte} 与 {@code byte} 比较会<b>自动拆箱</b> ——
     * {@code toStatus} 为 null 时是 NPE，而这里 null 恰恰是「参数校验该处理的输入」，
     * 不该以 NPE 的形式炸出来。
     * </p>
     *
     * <p>
     * 所以这里先判 null。三处都判过之后才拆箱，是安全的。
     * </p>
     */
    private static boolean isOffShelf(Byte toStatus) {
        return toStatus != null && toStatus == ContentStatusMachine.OFF_SHELF;
    }

    /**
     * 通知作者。失败只记日志，不回滚（理由见方法上的注释）。
     *
     * <p>
     * Day24 走同步 Feign，理由与通知同理：
     * 通知表是作者唯一可见的来源。但<b>状态变更已经提交</b>，
     * 这里失败绝不能抛 —— 否则管理员会看到 500，而内容其实已经下架了。
     * </p>
     *
     * <p>
     * 文案由这里拼，<b>包含具体理由</b>：作者有权知道为什么被驳回。
     * 内容超过 255 会被 interaction-service 拒（抛 4002），
     * 那也是「只记日志」处理的一部分 —— 宁可作者收不到通知，
     * 也不能让审核结果被一条超长文案拖累。
     * </p>
     *
     * <h3>⚠️ actorId 必须是「操作人」，不能是作者自己</h3>
     * <p>
     * notification-service 有一条铁律：{@code receiverId.equals(actorId)} 时
     * 直接 return（自己操作自己不通知）。如果这里把 actorId 填成作者，
     * receiver 和 actor 都是作者 → <b>通知被静默丢弃</b>，
     * 而且不报错、不打 warn（那是一条正常的 early return）。
     * 作者会永远不知道自己过了还是被驳回。
     * </p>
     *
     * <p>
     * actorId 的语义是「触发者」，审核的触发者是管理员；
     * 它的另一个作用是参与通知唯一索引
     * {@code (receiver_id, type, related_id, actor_id)} ——
     * 同一个管理员重复审核同一条内容只会留一条通知（幂等），
     * 换一个管理员则各有一条（该让两个人都知道）。
     * </p>
     */
    private void notifyAuthor(Content content, Byte toStatus, String reason, Long operatorId) {
        if (content.getUserId() == null) {
            return;
        }
        try {
            boolean offShelf = isOffShelf(toStatus);
            String text = offShelf
                    ? "你的内容《" + content.getTitle() + "》被下架：" + reason
                    : "你的内容《" + content.getTitle() + "》已通过审核";
            interactionFeignClient.createNotification(content.getUserId(), content.getId(),
                    NotificationType.REVIEW, text, operatorId);
        } catch (Exception e) {
            log.warn("审核通知发送失败（不影响审核结果）contentId={} reason={}",
                    content.getId(), e.getMessage());
        }
    }
}
