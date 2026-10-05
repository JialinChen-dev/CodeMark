package com.codemark.interaction.service;

import com.codemark.interaction.entity.ContentLike;
import com.baomidou.mybatisplus.extension.service.IService;
import com.codemark.interaction.dto.LikeResultVO;

/**
 * 点赞服务（契约 3.1 / 3.2，Day21）。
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
     * 我的点赞状态（契约 3.2）。
     */
    boolean isLiked(Long contentId, Long userId);
}