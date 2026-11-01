package com.codemark.interaction.service;

import com.codemark.common.result.PageVO;
import com.codemark.interaction.dto.CommentCreateDTO;
import com.codemark.interaction.dto.CommentVO;
import com.codemark.interaction.entity.ContentComment;
import com.baomidou.mybatisplus.extension.service.IService;

/**
 * 评论服务（契约 3.3–3.5）。
 *
 * <p>Day22 已实现全部三个：折叠归一化、分页口径、逻辑删除。</p>
 */
public interface ContentCommentService extends IService<ContentComment> {

    /**
     * 发表评论（契约 3.4）。
     *
     * <p>内部完成「折叠」：传进来的 {@code parentId} 若本身是回复，
     * 会归一到它的根评论，同时把 {@code replyUserId} 记成真实被回复者。</p>
     *
     * <p><b>返回 VO 而不是实体</b>：出参组装（含跨服务取昵称）只在
     * {@link com.codemark.interaction.service.impl.ContentCommentServiceImpl}
     * 里发生一次。曾经 Controller 侧另有一份 toVO，它漏了
     * {@code replyUserNickname} —— 列表接口有、新建接口没有，
     * 用户刚发的回复看不出在回复谁。两份组装逻辑必然漂移。</p>
     *
     * @param userId 当前用户（来自可信头，不采信请求体）
     * @param dto    请求体
     * @return 与列表接口<b>形状完全一致</b>的评论 VO
     */
    CommentVO create(Long userId, CommentCreateDTO dto);
    /**
     * 查评论列表（契约 3.3）。
     *
     * <p><b>分页对象是「根评论」</b>：{@code total} 与 {@code records} 都只数根评论，
     * 每条根评论内联自己的 {@code replies}（永不为 null）。
     * 3 根 + 97 回复时 total 是 3，不是 100。</p>
     *
     * @param contentId 内容 ID
     * @param parentId  null 或 0 = 根评论；传值 = 某根评论下的回复
     * @param page      页码，非法值当未传（不 400）
     * @param size      每页条数，非法值当未传，上限 50
     */
    PageVO<CommentVO> list(Long contentId, Long parentId, Long page, Long size);

    /**
     * 删除评论（契约 3.5，逻辑删除 {@code status=1}）。
     *
     * <p>权限三选一：评论作者本人 / 内容作者 / 管理员。已删除的再删一次幂等返回成功。</p>
     *
     * @param userId        当前用户
     * @param commentId     评论 id
     * @param contentAuthor 内容作者 id（由调用方传入，避免跨服务反查）
     * @param isAdmin       调用方是否管理员
     */
    void delete(Long userId, Long commentId, Long contentAuthor, boolean isAdmin);

    /**
     * 批量评论真值（Day33 通道 C 对账用）：只数根评论。
     *
     * <p>每个入参都返回一项，没有评论的补 0；口径与列表 total 一致，
     * 否则对账会把「回复」也算进去，越修越偏。</p>
     */
    java.util.List<com.codemark.common.feign.ContentIdCountVO> countComments(
            java.util.List<Long> contentIds);
}
