package com.codemark.content.service;

import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.dto.ContentListQuery;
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
     * 发布内容（图文 / 视频），契约见 api.md 2.5。
     *
     * <p>原子操作：content 主表、video_meta（仅视频）、content_tag_rel 关联
     * 三张表必须同生共死 —— 任一失败整体回滚，否则留下「不挂在任何标签下、
     * 业务上永远查不到」的静默脏数据。</p>
     *
     * @param userId 发布者 ID（Controller 从 UserContextHolder 翻译而来，显式传参保证可测性）
     * @param dto    请求白名单，见 {@link ContentCreateDTO}
     * @return 新建内容 ID + 初始状态（恒为 0 待审核）
     */
    ContentPublishVO publish(Long userId, ContentCreateDTO dto);

    /**
     * 内容列表（公开接口），契约见 api.md 2.2。
     *
     * <p>仅返回 status=1；两段式组装 author/tags，查询次数与页大小无关。
     * 纯读无事务 —— Feign 在这里不违反「事务内禁慢 IO」。</p>
     *
     * @param params 归一化后的分页参数（非法值已当未传回退）
     * @param query  归一化后的筛选条件
     */
    PageVO<ContentBriefVO> listBriefs(PageParams params, ContentListQuery query);

    /**
     * 内容详情（公开接口，身份可选），契约见 api.md 2.3。
     *
     * <p>卫语句顺序：2001 不存在 → 2002 不可见（status≠1 且非作者本人/管理员）。
     * 副作用：异步浏览量 +1（原子自增，失败只记日志）。</p>
     *
     * @param contentId 内容 ID
     * @param requester 请求者上下文，未登录为 null（公开路径身份可选）
     */
    ContentDetailVO getDetail(Long contentId, UserContext requester);

    /**
     * 批量统计用户的已发布内容数与获赞总数（契约 1.6 的数据源）。
     *
     * <p>一次 GROUP BY 覆盖全部入参，与列表组装 author/tags 是同一个套路：
     * 查询次数与入参个数无关。返回结果只含有已发布内容的用户，
     * 其余由调用方补 0（本接口不替调用方做「补零」这个展示决策）。</p>
     *
     * @param userIds 用户ID列表，null 或空返回空列表
     */
    List<ContentStatsVO> statsByUserIds(List<Long> userIds);
}
