package com.codemark.content.service;

import com.codemark.common.feign.ContentCountRow;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.utils.UserContext;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.dto.ContentListQuery;
import com.codemark.content.dto.MineContentsQuery;
import com.codemark.content.dto.AdminContentQuery;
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
     * 内容搜索（公开接口，契约 api.md 2.10）。
     *
     * <p>契约要求「keyword 为空 → <b>400</b>，不是 200 + 空结果」。
     * 两者对前端的含义完全不同：400 是「请提示用户输入」，
     * 空结果是「搜了但没找到，显示空态」。混成一种，界面就分不清这两件事。</p>
     *
     * <p>而 {@code @RequestParam} 只能表达「必填」，表达不了「trim 后非空、且 ≤32 字」——
     * {@code ?keyword=   }（全空白）能通过必填校验。所以校验放这里，
     * 用参数层的通用码 {@link com.codemark.common.exception.ErrorCode#PARAM_INVALID}（400）
     * 而不是业务码：api.md 0.3 明确「参数层错误一律 400，不新造业务码」。</p>
     *
     * @param params  归一化后的分页参数（非法值当未传回退，与列表同一套）
     * @param keyword 原始关键词；null / 空白 / 超长都抛 {@code PARAM_INVALID}
     * @throws com.codemark.common.exception.BusinessException keyword 不合法时
     */
    PageVO<ContentBriefVO> searchBriefs(PageParams params, String keyword);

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
     * 各用户的<b>全部</b>内容数（契约 4.3，后台用户列表用）。
     *
     * <h3>⚠️ 与 {@link #statsByUserIds} 的区别是<b>两个维度</b>，不是同一个数</h3>
     * <table border="1">
     *   <caption>同一条内容，两个数字</caption>
     *   <tr><th></th><th>statsByUserIds</th><th>本方法</th></tr>
     *   <tr><td>口径</td><td>仅 status=1（已发布）</td><td><b>全部</b>（含待审与已下架）</td></tr>
     *   <tr><td>无内容的用户</td><td>返回 0 值行</td><td><b>不出现在结果里</b></td></tr>
     * </table>
     *
     * <p>为什么不能复用 {@link #statsByUserIds}：一个发了 50 条、47 条被下架的用户，
     * 用它算出来是「3 条」。管理员据此判断「这人没产出」，
     * 而实际上他刷了 50 条 —— 正好与后台要抓的行为相反。</p>
     *
     * <p>「无内容不出现在结果里」这个约定写在
     * {@link ContentCountRow} 的类注释里，两边都要看 ——
     * 混用两种约定会让调用方错补或漏补，且都不报错。</p>
     */
    List<ContentCountRow> countAllByUserIds(List<Long> userIds);

    /**
     * 原子自增点赞数，返回自增后的最新值（Day21，ADR-018 决策 B）。
     *
     * <p>门禁写在 SQL 里：只有 {@code status = 1}（已发布）的内容能加计数。
     * 影响 0 行时回读一次分类 —— 内容不存在抛 2001，存在但非已发布抛 2002。</p>
     */
    int addLikeCount(Long id, int delta);

    /**
     * 点赞一次：调用 {@link #addLikeCount} 并带回内容作者（决策 4）。
     *
     * <p>作者是发点赞通知的必需项，与计数合成一次调用可省一次跨服务往返；
     * 内容已被删除时 {@code authorId} 为 null，调用方跳过通知，不猜。</p>
     */
    ContentLikeOutcomeVO likeOnce(Long id);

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
     * 内容作者 id；内容不存在返回 {@code null}。
     *
     * <p>供 interaction-service 算「内容作者也能删/清理评论区」这类权限，
     * 以及给内容作者发评论通知。<b>null 必须被调用方显式判</b> ——
     * 「用 null 冒充作者」是这条链路上最容易埋的洞（见
     * {@code ContentCommentServiceImpl.canDelete}）。</p>
     *
     * <p>⚠️ 不要用 {@link #statsByUserIds} 顶替：那条的入参是 userIds，
     * 返回的 userId 是入参回显，不是这条内容的作者。参数类型相同不等于口径相同。</p>
     */
    Long findAuthorId(Long id);

    /**
     * 个人主页内容列表（契约 1.9）。
     *
     * <p>入参是<b>已判定过</b>的 {@link MineContentsQuery}：谁是作者、能看哪些状态，
     * 在判定层就已尘埃落定，这里只负责取数。这样「越权拦截在 SQL 层」不需要本方法
     * 再来一遍 —— 它拿到的 status 就是那个要进 WHERE 的值。</p>
     */
    PageVO<ContentBriefVO> pageMineContents(PageParams params, MineContentsQuery query);

    /**
     * 后台审核列表（契约 4.1）。
     *
     * <h3>⚠️ 本方法<b>不判权限</b>，它假定调用方已经是管理员</h3>
     * <p>两道门都在别处：网关按 {@code /api/admin/**} 查库判 admin（fail-close），
     * {@code UserContextInterceptor} 再判一次 {@code X-Roles-Verified=true} + admin。
     * 这里再判一遍等于出现三个可能不一致的判定点。</p>
     *
     * <p>与 {@link #pageMineContents} 的区别正是「谁来判」：
     * 那个方法的入参带 authorId，因为「能看谁的内容」必须由判定层定；
     * 这个方法的筛选条件与用户身份无关（审核队列跨作者），
     * 所以入参只有一个已归一化的 {@link AdminContentQuery}。</p>
     */
    PageVO<ContentBriefVO> pageAdminContents(PageParams params, AdminContentQuery query);

    // ------------------------------------------------------------------
    // Day33：异步点赞的只读入口 + 评论计数写入
    // ------------------------------------------------------------------

    /**
     * 首个点赞的门禁上下文（Day33 通道 A）。
     *
     * <p>异步路径不能再靠 {@link #likeOnce} 做门禁（那个会直接改计数），
     * 所以单独给一个只读入口：不存在 2001、非已发布 2002，并带回最新计数与作者。</p>
     */
    com.codemark.common.feign.LikeContextVO likeContext(Long id);

    /**
     * 只读当前点赞数（不带门禁）。
     *
     * <p>幂等分支（已点赞再点）用它：内容后来被删，仍按 Day21 语义返回 200，
     * 不能突然变成 2001。Redis 为 cold / 不可用时回退 DB。</p>
     */
    int liveLikeCount(Long id);

    /**
     * 评论计数 +1（Day33 通道 C，只由根评论调用）。
     *
     * <p>不带 status 门禁：评论是历史事实，内容下架后计数仍应保留。</p>
     */
    int addCommentCount(Long id, int delta);

    /**
     * 评论计数 -1，计数已为 0 时不减；内容不存在抛 2001。
     */
    int subCommentCount(Long id);
}
