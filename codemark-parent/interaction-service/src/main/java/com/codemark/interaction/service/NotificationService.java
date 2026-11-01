package com.codemark.interaction.service;

import com.codemark.common.result.PageVO;
import com.codemark.interaction.dto.NotificationVO;
import com.codemark.interaction.entity.Notification;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 系统通知服务（契约 3.9–3.11）。
 *
 * <p><b>Day23 只做「拉」（pull）</b>：前端主动查列表与未读数，<b>不轮询</b>。
 * 二期做「推」（push）：复用 {@code /ws/danmaku} 长连接加
 * {@code /topic/notification/{userId}} topic。完整演进与理由见 api.md 7.1。</p>
 *
 * <p>一句话记：<b>通知表是唯一真相，推送只是加速器</b> ——
 * 所以 3.9/3.10 这两个拉接口在任何阶段都不删。</p>
 */
public interface NotificationService extends IService<Notification> {

    /**
     * 发点赞通知（幂等）。
     *
     * <p>去重键 {@code (receiverId, type, relatedId, actorId)}：
     * 「点赞 → 取消 → 再点赞」只产生一条。别人点赞会各收一条
     * （这靠 actorId 参与唯一键 —— 缺它就会漏通知）。</p>
     *
     * <p>自己操作自己<b>不产生</b>通知。落库默认<b>同步</b>（通知表是用户唯一可见来源）；
     * Day33 起打开 {@code codemark.kafka.enabled} 后改为异步：发布失败<b>回退同步写</b>，
     * 消费失败不 ack，靠唯一索引吸收重复。前提变了，但「不能静默丢」这条判断仍然有效。</p>
     *
     * @param receiverId 接收人（内容作者）
     * @param actorId    触发者（点赞的人）
     * @param contentId  被点赞的内容
     */
    void notifyLike(Long receiverId, Long actorId, Long contentId);

    /**
     * 发评论通知（幂等）。
     *
     * @param commentId 作为 relatedId —— 粒度到"哪条评论"，
     *                  而不是"哪条内容"（否则同一条内容下的两条评论会去重成一条）
     */
    void notifyComment(Long receiverId, Long actorId, Long contentId, Long commentId);

    /**
     * 发系统通知。没有触发者，{@code actorId} 与 {@code relatedId} 落哨兵值 0。
     */
    void notifySystem(Long receiverId, String content);

    /**
     * 通用发通知（跨服务用，契约 3.9 的写侧）。
     *
     * <h3>为什么要有它，而不是让调用方各自拼 insert</h3>
     * <p>审核通知需要「自定义 type + 自定义文案 + 真实 actorId」，
     * 三条都在 {@link #notifyLike} / {@link #notifyComment} 的固定形态之外。
     * 而「自己操作自己不通知」与四列幂等键这两条规则<b>不能被绕开</b> ——
     * 每个调用方自己写 insert 就意味着其中一条迟早被漏掉。</p>
     *
     * <h3>⚠️ {@code actorId} 是「操作人」，不能填 receiver</h3>
     * <p>填错的话 {@code receiverId.equals(actorId)} 命中「自己操作自己不通知」，
     * 通知被<b>静默丢弃且不打日志</b>。
     * 审核场景下这是真实发生的 bug（初版就填了内容作者）。</p>
     *
     * @param type 通知类型，取值见 {@code NotificationType}
     * @return 新通知 id；<b>被过滤或已存在时返回 0</b>（不报错、不区分这两种情况）
     */
    Long notify(Long receiverId, Long actorId, Integer type, Long relatedId, String content);

    /**
     * 唯一通知落库出口（Day33）：同步路径与 Kafka 消费者共用。
     *
     * <p>⚠️ 业务代码优先用 {@link #notifyLike} / {@link #notifyComment} / {@link #notify}：
     * 它们负责「发布时定稿文案」与「开关分支」。直接调它等于绕过这两条约定。</p>
     *
     * @return 新通知 id；被过滤或已存在时返回 0（不报错、不区分这两种情况）
     */
    Long writeNotification(Long receiverId, Long actorId, int type, Long relatedId,
                           Long bizSubId, String content);

    /**
     * 未读通知数（契约 3.10，顶栏红点）。
     *
     * @return 0 条时返回 0，不返回 null
     */
    long unreadCount(Long receiverId);

    /**
     * 通知列表（契约 3.9）。
     *
     * @param isRead null = 全部；0 未读；1 已读。<b>空串等同 null</b>，
     *               不能变成 0（契约 3.11 第 3 条）
     * @param type   null = 全部；1 点赞 2 评论 3 系统
     */
    PageVO<NotificationVO> list(Long receiverId, Integer isRead, Integer type,
                                Long page, Long size);

    /**
     * 标记单条已读（<b>幂等</b>，契约 3.11 第 4 条）。
     *
     * <p>已读的再标一次返回 200 + 当前未读数，<b>不返回 3007</b>。</p>
     *
     * @return 操作后的未读数，前端直接用它校准红点，不用再查一次
     */
    int markRead(Long receiverId, Long notificationId);

    /** 全部已读，同样幂等。@return 操作后的未读数（恒为 0） */
    int markAllRead(Long receiverId);
}
