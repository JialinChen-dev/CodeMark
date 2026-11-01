package com.codemark.interaction.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.PageVO;
import com.codemark.interaction.dto.CommentCreateDTO;
import com.codemark.interaction.dto.CommentPageParams;
import com.codemark.interaction.dto.CommentVO;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.service.ContentCommentService;
import com.codemark.interaction.service.NotificationService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 评论实现（Day22 L1）。
 */
@Slf4j
@Service
public class ContentCommentServiceImpl extends ServiceImpl<ContentCommentMapper, ContentComment>
        implements ContentCommentService {

    /**
     * 根评论哨兵值：{@code parent_id = 0} 表示"没有父评论"。
     *
     * <p>
     * 与 DDL 的 DEFAULT 0 保持一致，这里不能写 null。
     * </p>
     *
     * <p>
     * 为什么根评论用 0 而不是 null：DDL 是 {@code parent_id BIGINT NOT NULL DEFAULT 0}，
     * 0 是哨兵值。用 null 会让"判断根评论"和"按 parent_id 分组"变成两套逻辑，
     * 而且 MySQL 唯一索引不认为两个 NULL 互为重复（notification.actor_id 已踩过）。
     * </p>
     */
    private static final Long ROOT_ID = 0L;

    private static final byte STATUS_NORMAL = 0;
    private static final byte STATUS_DELETED = 1;

    private final CommentAssembler commentAssembler;
    private final NotificationService notificationService;
    private final ContentFeignClient contentFeignClient;

    /**
     * 三个依赖各有各的必要性，少一个都会让「通知」或「清理权」静默失效：
     * <ul>
     * <li>{@code commentAssembler} —— 组装作者昵称（3.3 / 3.4 的内联字段）</li>
     * <li>{@code notificationService} —— 3.4 的副作用，缺了它通知永远不发</li>
     * <li>{@code contentFeignClient} —— 根评论要通知内容作者，必须能查作者</li>
     * </ul>
     */
    public ContentCommentServiceImpl(CommentAssembler commentAssembler,
            NotificationService notificationService,
            ContentFeignClient contentFeignClient) {
        this.commentAssembler = commentAssembler;
        this.notificationService = notificationService;
        this.contentFeignClient = contentFeignClient;
    }

    // ======================================================================
    // 3.4 发表评论
    // ======================================================================

    /**
     * 落库 + 组装出参 + 发通知。
     *
     * <p>
     * 组装<b>必须</b>走 {@link #toVO} 这条与列表共用的路径：
     * 它保证 {@code replyUserNickname} 被填上。Controller 里曾经另有一份
     * toVO，漏了这个字段 —— 表现是列表里「回复 @某人」正常，
     * 而用户刚发的那条看不出在回复谁。两份组装逻辑必然漂移。
     * </p>
     */
    @Override
    public CommentVO create(Long userId, CommentCreateDTO dto) {
        Normalized normalized = normalize(dto.getParentId(), userId);

        ContentComment comment = new ContentComment();
        comment.setContentId(dto.getContentId());
        comment.setUserId(userId);
        comment.setContent(dto.getContent());
        comment.setParentId(normalized.parentId());
        comment.setReplyUserId(normalized.replyUserId());
        comment.setStatus(STATUS_NORMAL);
        baseMapper.insert(comment);

        // Day33 通道 C：只有根评论动计数；回复不计入（口径与列表 total 一致）
        if (ROOT_ID.equals(comment.getParentId())) {
            increaseCommentCount(comment.getContentId());
        }

        // 通知必须在评论**落库之后**发，且**不参与**评论的成败（见 notifyRecipients 的降级说明）
        notifyRecipients(comment, normalized.replyUserId());

        // 单行组装：用户 id 集合 = 评论者 + 被回复者
        // （后者可能为 null，usersToFetch 与 byIds 都会滤掉）
        List<ContentComment> one = List.of(comment);
        Map<Long, UserBriefVO> users = commentAssembler.byIds(usersToFetch(List.of(), one));
        return toVO(comment, users, null);
    }

    /**
     * 发评论通知（契约 3.4 的副作用）。
     *
     * <h3>🔴 通知写侧曾整段没接线</h3>
     * <p>
     * {@code NotificationServiceImpl} 把三道过滤和幂等插入都写好了，
     * 但整个 interaction-service 的<b>主代码里没有一个地方调用它</b> ——
     * 只有测试和 {@code InternalNotificationController}（给审核通知用的那个入口）用。
     * 症状是「评论发出去了，被回复者永远收不到通知」，
     * 而且<b>没有任何报错</b>：接口返回 200，评论确实入库了，
     * 唯一"没发生"的是一条谁也没去查的通知。
     * </p>
     *
     * <h3>接收人是谁：回复→被回复者，根评论→内容作者</h3>
     * <p>
     * 两条规则的依据是「谁有权关心这件事」：
     * 回复某人时，被回复者是最该知道的人（内容作者未必关心别人之间的对话）；
     * 而根评论没有回复对象，能通知的就只有内容作者。
     * </p>
     *
     * <p>
     * ⚠️ <b>回复时只通知被回复者，不再同时通知内容作者</b> ——
     * 两个人回复同一段对话时，内容作者会收到一串与自己无关的通知，
     * 红点涨了却不知道该点进哪一条，这是通知系统最典型的劝退体验。
     * </p>
     *
     * <h3>为什么降级是 fail-open 而不是 fail-close</h3>
     * <p>
     * 通知发不出去绝不能让评论发不出去：评论已经落库了，
     * 让用户看到「评论失败」只会让他以为白写了，然后重发一遍 ——
     * 数据里就多了一条重复评论。这里 catch 住只 warn，
     * 与 {@code ContentReviewServiceImpl.notifyAuthor} 的决策一致。
     * </p>
     */
    private void notifyRecipients(ContentComment comment, Long replyUserId) {
        try {
            if (replyUserId != null) {
                // 回复：通知被回复者
                notificationService.notifyComment(replyUserId, comment.getUserId(),
                        comment.getContentId(), comment.getId());
                return;
            }
            // 根评论：通知内容作者。作者查不到就跳过，不猜。
            Long contentAuthor = resolveContentAuthor(comment.getContentId());
            if (contentAuthor == null) {
                log.debug("根评论无内容作者可通知：contentId={}", comment.getContentId());
                return;
            }
            notificationService.notifyComment(contentAuthor, comment.getUserId(),
                    comment.getContentId(), comment.getId());
        } catch (Exception e) {
            // 见上方 fail-open 说明：通知是旁路，评论本身已经成功落库。
            // 不外抛 —— 外抛会让 GlobalExceptionHandler 把 200 变成 500，
            // 用户看到「评论失败」，但库里其实已经有这条评论了。
            log.warn("评论通知发送失败（不影响评论本身）：commentId={} err={}",
                    comment.getId(), e.getMessage());
        }
    }

    /**
     * 内容作者 id，走 content-service 的<b>作者查询</b>。
     *
     * <p>
     * ⚠️ 刻意不用 {@code getStats}：那个入参是 userIds、返回的是入参回显，
     * 传 contentId 进来会把 contentId 自己当成作者（详见
     * {@code ContentFeignClient.findContentAuthor} 的注释）。
     * </p>
     */
    private Long resolveContentAuthor(Long contentId) {
        try {
            var result = contentFeignClient.findContentAuthor(contentId);
            return result == null || !result.isSuccess() ? null : result.getData();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 把「客户端传来的 parentId」翻译成「该存进哪两列」。
     *
     * <p>
     * 这是 Day22 的 L1 心脏。折叠的那两行就在
     * {@link #storedParentId(ContentComment)} 里。
     * </p>
     *
     * <h3>折叠是「折叠」，不是「拒绝」</h3>
     * 用户点了一条<b>回复</b>的"回复"按钮，如果直接拒绝，界面上就是按钮坏了。
     * 所以这里的做法是把结构折回两层，同时记住真实被回复者：
     * 
     * <pre>
     *   根评论 A ──&gt; 回复 B，用户点 B 的回复按钮
     *     存入 parent_id     = A      （结构：折回根，让查询能捞到）
     *     存入 reply_user_id = B的作者 （语义：界面显示「回复 @B」）
     * </pre>
     * 
     * 两列各管一件事：{@code parent_id} 决定"挂在哪"，{@code reply_user_id} 决定"@谁"。
     * 合成一列就必然牺牲其中一个 —— 这是 Day22 唯一需要记住的结构决策。
     *
     * @param requestedParentId 客户端想回复的评论 id，null 或 0 表示建根评论
     * @param userId            当前用户（用来拒绝回复自己）
     * @return parentId 与 replyUserId，前者可能是「根」的 id 而非 requestedParentId
     */
    private Normalized normalize(Long requestedParentId, Long userId) {
        if (requestedParentId == null || ROOT_ID.equals(requestedParentId)) {
            // 建根评论：没有回复目标，所以 reply_user_id 必须是 null 而不是 0。
            // 这里 null 是安全的 —— reply_user_id 不在任何唯一索引里。
            return new Normalized(ROOT_ID, null);
        }

        ContentComment parent = baseMapper.selectById(requestedParentId);
        // 「不存在」和「已删除」不分开报错：契约 3.4 明确两者都返回 3008。
        // 对用户而言"我要回复的那条已经不在了"是同一件事，
        // 给两个错误码只会让前端多写一个分支，而用户看不出区别。
        if (parent == null || parent.getStatus() == null || parent.getStatus() != STATUS_NORMAL) {
            // 挂到不存在的父级上会产出孤儿数据：这条评论按 parent_id 永远查不出来，
            // 但它确实占着 content.comment_count —— 明细和计数永久对不上，
            // 而且没有任何报错指向真正的原因。
            throw new BusinessException(ErrorCode.REPLY_TARGET_NOT_FOUND);
        }
        if (parent.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.CANNOT_REPLY_SELF);
        }

        return new Normalized(storedParentId(parent), parent.getUserId());
    }

    /**
     * 折叠本体：该存进 {@code parent_id} 的值。
     *
     * <p>
     * 父评论自己就是根 → 存它自己；父评论是回复（{@code parent_id != 0}）→
     * 存<b>它的根</b>，而不是它自己。
     * </p>
     *
     * <p>
     * 为什么不能存父评论自己：那会让这条新评论变成第三层。后果有两层 ——
     * ① 前端按"根评论 → 回复列表"渲染，结构塌成错位；
     * ② 契约 3.3 的列表是「按 parentId 查某根下的回复」，
     * 这条挂在了一个"被当作根"的回复下面，按根查永远查不到它。
     * </p>
     */
    private Long storedParentId(ContentComment parent) {
        return (parent.getParentId() != null && !ROOT_ID.equals(parent.getParentId()))
                ? parent.getParentId()
                : parent.getId();
    }

    // ======================================================================
    // 3.3 评论列表
    // ======================================================================

    /**
     * 查评论列表（契约 3.3）。
     *
     * <h3>分页对象是「根评论」，不是「全部评论」</h3>
     * 3 根 + 97 回复时：{@code records} 是那 3 条根评论（各自带自己的 replies），
     * {@code total = 3}。<b>若 total 按全量算成 100，前端显示 10 页，翻到第 2 页返回 0 条</b> ——
     * 用户看到"有 100 条评论"却翻出空白。这是最容易被忽略、也最难被单测发现的一类错
     * （两个数字各自都对，只有放在一起才错）。
     *
     * @param contentId 内容 ID
     * @param parentId  null 或 0 = 根评论；传值 = 某根评论下的回复
     * @param page      页码，非法值当未传
     * @param size      每页条数，非法值当未传，上限 50
     */
    @Override
    public PageVO<CommentVO> list(Long contentId, Long parentId, Long page, Long size) {
        CommentPageParams params = CommentPageParams.of(page, size);

        // 查某根下的回复：分页对象也是「那一个根」的回复，总数就是它的回复数
        if (parentId != null && !ROOT_ID.equals(parentId)) {
            List<ContentComment> replies = baseMapper.selectRepliesByRootIds(List.of(parentId));
            List<CommentVO> vos = assemble(replies, true);
            return PageVO.of(vos, replies.size(), params.page(), params.size());
        }

        List<ContentComment> roots = baseMapper.selectRoots(contentId, params.offset(), params.size());
        if (roots.isEmpty()) {
            // 空集合是正常输入（这条内容就是没有评论）。
            // 直接 return 而不是发一次 IN () —— 那是 SQL 语法错误，不是「没命中」。
            return PageVO.of(List.of(), 0, params.page(), params.size());
        }
        // total 数的是「根评论」，不是全部评论。这一行是 Day22 分页口径的全部关键。
        long total = baseMapper.countRoots(contentId);

        List<Long> rootIds = roots.stream().map(ContentComment::getId).toList();
        // 一次捞完本页所有根评论的回复 —— 每条根评论查一次是 N+1，N = 每页根评论数
        List<ContentComment> replies = baseMapper.selectRepliesByRootIds(rootIds);
        Map<Long, List<ContentComment>> repliesByParent = replies.stream()
                .collect(Collectors.groupingBy(ContentComment::getParentId,
                        LinkedHashMap::new, Collectors.toList()));

        Map<Long, UserBriefVO> users = commentAssembler.byIds(usersToFetch(roots, replies));

        List<CommentVO> records = roots.stream()
                .map(root -> toVO(root, users, repliesByParent.get(root.getId())))
                .toList();
        return PageVO.of(records, total, params.page(), params.size());
    }

    /**
     * 收集需要跨服务取信息的用户 id：所有作者 + 所有被回复者。
     *
     * <p>
     * 漏掉被回复者会让 {@code replyUserNickname} 永远是占位昵称，
     * 而契约 3.3 要求它内联 —— 前端少发一次请求就靠这个字段。
     * </p>
     */
    private static Set<Long> usersToFetch(List<ContentComment> roots, List<ContentComment> replies) {
        Set<Long> ids = new java.util.LinkedHashSet<>();
        roots.forEach(c -> ids.add(c.getUserId()));
        replies.forEach(c -> {
            ids.add(c.getUserId());
            if (c.getReplyUserId() != null) {
                ids.add(c.getReplyUserId());
            }
        });
        ids.remove(null);
        return ids;
    }

    /** 组装一批评论（{@code isReply=true} 时不嵌 replies —— 最多两层）。 */
    private List<CommentVO> assemble(List<ContentComment> rows, boolean isReply) {
        Map<Long, UserBriefVO> users = commentAssembler.byIds(usersToFetch(List.of(), rows));
        return rows.stream().map(c -> toVO(c, users, null)).toList();
    }

    /**
     * 单行转 VO。
     *
     * @param replies 该根评论下的回复；<b>null 表示「这是回复行」或「没有回复」</b>，
     *                两种情况都会得到空列表 —— 语义上「最多两层」，回复行不再嵌套。
     */
    private CommentVO toVO(ContentComment c, Map<Long, UserBriefVO> users,
            List<ContentComment> replies) {
        CommentVO vo = new CommentVO();
        vo.setId(c.getId());
        vo.setContentId(c.getContentId());
        vo.setParentId(c.getParentId());
        vo.setReplyUserId(c.getReplyUserId());
        vo.setContent(c.getContent());
        vo.setCreatedAt(c.getCreatedAt());
        vo.setUser(users.get(c.getUserId()));

        UserBriefVO replyUser = c.getReplyUserId() == null ? null : users.get(c.getReplyUserId());
        vo.setReplyUserNickname(replyUser == null ? null : replyUser.getNickname());

        // ⚠️ replies 永不为 null。null 会让前端 v-for 抛 TypeError，整个评论区白屏。
        List<CommentVO> children = new ArrayList<>();
        if (replies != null) {
            for (ContentComment child : replies) {
                children.add(toVO(child, users, null));
            }
        }
        vo.setReplies(children);
        // 根评论才有意义的字段。回复行也填 0 而不是 null：
        // 前端拿它做 v-if 判断，null 会被当成"有值"，于是显示一个空回复区。
        vo.setReplyCount(children.size());
        return vo;
    }

    // ======================================================================
    // 3.5 删除评论
    // ======================================================================

    /**
     * 删除评论（契约 3.5，逻辑删除）。
     *
     * <p>
     * <b>权限三选一</b>：评论作者本人 / 内容作者 / 管理员。
     * 注意「内容作者」这条 —— 评论是别人发在我内容下的，
     * 我作为内容作者有清理自己评论区垃圾的权利。
     * </p>
     *
     * <p>
     * <b>幂等</b>：已删除的再删一次返回成功，不报 3008。
     * 用户重复点删除、或网络重试，不该看到报错。
     *
     * @param userId        当前用户
     * @param commentId     评论 id
     * @param contentAuthor 内容作者 id（由调用方从 content-service 取，避免跨服务反查）
     * @param isAdmin       调用方是否管理员（两道门之一，控制器层已查过库）
     */
    @Override
    public void delete(Long userId, Long commentId, Long contentAuthor, boolean isAdmin) {
        ContentComment comment = baseMapper.selectById(commentId);
        if (comment == null) {
            throw new BusinessException(ErrorCode.REPLY_TARGET_NOT_FOUND);
        }
        if (comment.getStatus() != null && comment.getStatus() == STATUS_DELETED) {
            // 幂等：已经删过了，什么都不做也不报错
            return;
        }
        if (!canDelete(comment, userId, contentAuthor, isAdmin)) {
            // 用 3008 而不是 403：这是"你没资格碰这条"，但从外部看不出区别，
            // 而 403 会让前端弹出"权限不足"的红字，用户更困惑。
            throw new BusinessException(ErrorCode.REPLY_TARGET_NOT_FOUND);
        }

        // ⚠️ 只改 status，刻意不碰 content / reply_user_id 等其他字段：
        // 读-改-写会把这一瞬间读到的所有字段一起提交，覆盖别人的并发修改且两边都 200。
        // 条件更新（WHERE status = 0）：只有真正完成 0→1 流转的那一次才允许减计数；
        // 用 updateById 的话两个并发删除都会影响 1 行，comment_count 会被减两次。
        int affected = baseMapper.markDeleted(commentId);

        // Day33 通道 C：只对根评论减 1，且必须由「本次真的删掉了」驱动
        if (affected > 0 && ROOT_ID.equals(comment.getParentId())) {
            decreaseCommentCount(comment.getContentId());
        }
    }

    /**
     * 评论计数 +1（fail-open，<b>不重试</b>）。
     *
     * <p>为什么不能重试：每次 create 都是新行，重试同一个请求的 +1 就变成 +2；
     * 一次失败直接放弃，靠无阈值对账按 {@code COUNT(root)} 修回。</p>
     */
    private void increaseCommentCount(Long contentId) {
        try {
            var result = contentFeignClient.increaseCommentCount(contentId);
            if (result == null || !result.isSuccess()) {
                log.warn("评论计数 +1 未成功（不影响评论）：contentId={} msg={}", contentId,
                        result == null ? "null" : result.getMsg());
            }
        } catch (Exception e) {
            log.warn("评论计数 +1 调用失败（不影响评论）：contentId={} err={}", contentId, e.getMessage());
        }
    }

    /** 评论计数 -1（fail-open，不重试）；失败留下的是多计，同样由对账修回 */
    private void decreaseCommentCount(Long contentId) {
        try {
            var result = contentFeignClient.decreaseCommentCount(contentId);
            if (result == null || !result.isSuccess()) {
                log.warn("评论计数 -1 未成功（不影响删除）：contentId={} msg={}", contentId,
                        result == null ? "null" : result.getMsg());
            }
        } catch (Exception e) {
            log.warn("评论计数 -1 调用失败（不影响删除）：contentId={} err={}", contentId, e.getMessage());
        }
    }

    @Override
    public List<com.codemark.common.feign.ContentIdCountVO> countComments(List<Long> contentIds) {
        if (contentIds == null || contentIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Integer> counts = new LinkedHashMap<>();
        List<com.codemark.common.feign.ContentIdCountVO> rows = baseMapper.countRootsByContentIds(contentIds);
        if (rows != null) {
            for (com.codemark.common.feign.ContentIdCountVO row : rows) {
                counts.put(row.getContentId(), row.getCount());
            }
        }
        List<com.codemark.common.feign.ContentIdCountVO> result = new ArrayList<>(contentIds.size());
        for (Long contentId : contentIds) {
            com.codemark.common.feign.ContentIdCountVO vo = new com.codemark.common.feign.ContentIdCountVO();
            vo.setContentId(contentId);
            vo.setCount(counts.getOrDefault(contentId, 0));
            result.add(vo);
        }
        return result;
    }

    private boolean canDelete(ContentComment comment, Long userId, Long contentAuthor, boolean isAdmin) {
        if (isAdmin) {
            return true;
        }
        if (comment.getUserId().equals(userId)) {
            return true;
        }
        // 内容作者：注意要防「用 null 冒充作者」—— contentAuthor 为 null 时必须 false
        return contentAuthor != null && contentAuthor.equals(userId);
    }

    /**
     * 归一化结果。
     *
     * @param parentId    结构上挂在哪（根评论 id）
     * @param replyUserId 真实被回复者（根评论时为 null）
     */
    private record Normalized(Long parentId, Long replyUserId) {
    }
}
