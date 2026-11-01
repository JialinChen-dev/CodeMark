package com.codemark.interaction.service;

import com.codemark.interaction.entity.ContentLike;
import com.baomidou.mybatisplus.extension.service.IService;
import com.codemark.interaction.dto.LikeResultVO;

import java.util.List;

/**
 * 点赞服务
 *
 * <p>幂等语义（ADR-018 决策 B）：重复点赞与重复取消都返回 <b>成功</b>，
 * 因为 POST / DELETE 的语义是「确保处于这个状态」而不是「切换状态」。
 * 网络重试不会把状态抖回去 —— 这也是契约不用 toggle 接口的原因。</p>
 */
public interface ContentLikeService extends IService<ContentLike> {

    /**
     * 点赞。已点赞时直接返回当前状态，<b>不重复改计数</b>。
     *
     * @param contentId 内容 ID
     * @param userId    当前用户
     * @return 操作后的状态与最新计数
     */
    LikeResultVO like(Long contentId, Long userId);

    /**
     * 取消点赞。未点赞时直接返回当前状态，不改计数。
     */
    LikeResultVO unlike(Long contentId, Long userId);

    /**
     * 我的点赞状态
     */
    boolean isLiked(Long contentId, Long userId);

    /**
     * 批量查「这些内容里哪些已被该用户点赞」（供 content-service 填详情 {@code liked}）。
     *
     * <p>空 contentIds 返回空列表，不查库：{@code IN ()} 是 SQL 语法错误而不是
     * 「没命中」，必须在卫语句拦下（与 content-service 的 mapTagsByContentIds 同一道防御）。</p>
     *
     * @return 已点赞的 contentId 子集；未点赞的不出现在结果里
     */
    List<Long> listLikedContentIds(Long userId, List<Long> contentIds);

    /**
     * 批量点赞真值（Day33 对账用）。
     *
     * <p>每个入参都返回一项：没有点赞行的 contentId 补 0。
     * 调用方只信「完整列表」—— 缺失说明对端不完整，那一轮对账不可信。</p>
     */
    List<com.codemark.common.feign.ContentIdCountVO> countLikes(List<Long> contentIds);
}