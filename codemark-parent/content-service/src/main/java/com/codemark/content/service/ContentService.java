package com.codemark.content.service;

import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.dto.ContentListQuery;
import com.codemark.content.dto.MineContentsQuery;
import com.codemark.content.dto.PageParams;
import com.codemark.content.entity.Content;
import com.codemark.content.vo.ContentBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.ContentPublishVO;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 内容主表 服务类
 *
 * @author codemark
 * @since 2026-09-10
 */
public interface ContentService extends IService<Content> {

    /**
     * 发布内容（图文 / 视频）
     *
     * 原子操作：content 主表、video_meta（仅视频）、content_tag_rel 关联
     * 三张表必须同生共死 —— 任一失败整体回滚，否则留下「不挂在任何标签下、
     * 业务上永远查不到」的静默脏数据。
     *
     * @param userId 发布者 ID（Controller 从 UserContextHolder 翻译而来，显式传参保证可测性）
     * @param dto    请求白名单，见 {@link ContentCreateDTO}
     * @return 新建内容 ID + 初始状态（恒为 0 待审核）
     */
    ContentPublishVO publish(Long userId, ContentCreateDTO dto);

    /**
     * 内容列表（公开接口）
     *
     * @param params 归一化后的分页参数（非法值已当未传回退）
     * @param query  归一化后的筛选条件
     */
    PageVO<ContentBriefVO> listBriefs(PageParams params, ContentListQuery query);

    /**
     * 内容详情（公开接口，身份可选）
     *
     * @param contentId 内容 ID
     * @param requester 请求者上下文，未登录为 null（公开路径身份可选）
     */
    ContentDetailVO getDetail(Long contentId, UserContext requester);

    /**
     * 批量统计用户的已发布内容数与获赞总数
     *
     * @param userIds 用户ID列表，null 或空返回空列表
     */
    List<ContentStatsVO> statsByUserIds(List<Long> userIds);

    /**
     * 原子自增点赞数，返回自增后的最新值（Day21，ADR-018 决策 B）。
     *
     * <p>内容不存在抛 {@code CONTENT_NOT_FOUND}（2001）。</p>
     */
    int addLikeCount(Long id, int delta);

    /**
     * 原子自减点赞数，计数已为 0 时不减并返回 0（Day21 防负数）。
     *
     * <p>内容不存在抛 {@code CONTENT_NOT_FOUND}（2001）——
     * 必须与「计数为 0」区分开，所以要多回读一次。</p>
     */
    int subLikeCount(Long id);

    /**
     * 只读点赞数。内容不存在返回 0（幂等路径要的是一个数字，不是一个异常）。
     */
    int getLikeCount(Long id);

    /**
     * 内容是否存在。供互动服务校验弹幕/点赞挂在真实内容上（契约 3.6 / 3.7 的 2001）。
     */
    boolean exists(Long id);

    /**
     * 个人主页内容列表（契约 1.9）。
     *
     * <p>入参是<b>已判定过</b>的 {@link MineContentsQuery}：谁是作者、能看哪些状态，
     * 在判定层就已尘埃落定，这里只负责取数。这样「越权拦截在 SQL 层」不需要本方法
     * 再来一遍 —— 它拿到的 status 就是那个要进 WHERE 的值。</p>
     */
    PageVO<ContentBriefVO> pageMineContents(PageParams params, MineContentsQuery query);
}
