package com.codemark.content.controller;

import com.codemark.common.feign.ContentCountRow;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.feign.LikeContextVO;
import com.codemark.common.result.Result;
import com.codemark.content.service.ContentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部接口：供 user-service 组装个人主页统计（api.md 1.6）。
 *
 * <p>为什么要走 internal 而不是让 user-service 直连 content 库：
 * 两个服务各有自己的库，跨库直连等于把服务边界拆掉 —— 一旦 user-service
 * 直接查 content 表，将来 content 分库、迁移、加缓存都会连带改 user-service。
 * 走服务间调用，数据的所有权始终在 content-service 手里。</p>
 *
 * <p>安全边界：网关只路由 {@code /api/**}，外部访问不到 {@code /internal/**}。
 * 与 user-service 的 InternalUserController 同一约定。</p>
 */
@Tag(name = "内部接口", description = "仅供其他微服务通过服务发现调用，不经过网关路由")
@RestController
@RequestMapping("/internal/contents")
public class InternalContentController {

    @Autowired
    private ContentService contentService;

    /**
     * 批量统计已发布内容数 / 获赞总数。
     *
     * <p>必须批量：个人主页看起来只查 1 个人，但将来列表页要同时显示多个作者的统计，
     * 逐个调就是把 N+1 从数据库搬到网络。一次调用回一批，成本与个数无关。</p>
     */
    @Operation(summary = "批量统计用户已发布内容", description = "只聚合 status=1；无内容的用户不出现在结果里，调用方补 0")
    @GetMapping("/stats")
    public Result<List<ContentStatsVO>> stats(
            @RequestParam(value = "userIds", required = false) List<Long> userIds) {
        return Result.success(contentService.statsByUserIds(userIds));
    }

    /**
     * 各用户的<b>全部</b>内容数（契约 4.3）。
     *
     * <h3>🔴 这条是 Spec 轴 review 抓出来的 P0</h3>
     * <p>{@code ContentFeignClient.countByUserIds} 从 Day24 就声明了，
     * 而本 Controller 上<b>没有对应端点</b>。缺口之所以全绿：
     * {@code UserAdminServiceImpl} 整段被 try-catch 包着（降级是有意的），
     * Feign 404 被吞成「整列 contentCount = null」，
     * 而我为「content-service 挂了」写的那条 null 测试<b>恰好把它兜住了</b> ——
     * 一条正确的降级测试，掩盖了「它一直挂」这个事实。</p>
     *
     * <p><b>教训</b>：降级路径的测试只能证明「降级时表现正确」，
     * 证明不了「降级<b>只是偶尔</b>发生」。后者需要一条不走降级的真实 HTTP 测试。</p>
     *
     * <p>⚠️ 与 {@code /stats} 的「无内容返回 0 值行」<b>刻意不同</b>：
     * 本端点不返回 0 值行，调用方 {@code getOrDefault(id, 0)} 补齐。
     * 两种约定混用会让调用方错补或漏补，且都不报错。</p>
     */
    @Operation(summary = "批量统计用户全部内容",
            description = "口径含待审核与已下架；无内容的用户不出现在结果里，调用方补 0")
    @GetMapping("/count-by-users")
    public Result<List<ContentCountRow>> countByUsers(
            @RequestParam(value = "userIds", required = false) List<Long> userIds) {
        return Result.success(contentService.countAllByUserIds(userIds));
    }

    /**
     * 点赞一次：门禁（仅已发布）与计数在同一条 UPDATE 里，并回读作者供发通知。
     *
     * <p>{@code delta} 版端点已删除：留着它等于留一条能绕过门禁的加计数入口。</p>
     */
    @Operation(summary = "点赞一次",
            description = "仅 status=1 可赞；返回最新计数与内容作者。不存在返回 2001，不可见返回 2002")
    @PostMapping("/{id}/like")
    public Result<ContentLikeOutcomeVO> like(@PathVariable("id") Long id) {
        return Result.success(contentService.likeOnce(id));
    }

    /**
     * 原子自减点赞数，计数已为 0 时不减并返回 0（Day21 防负数）。
     *
     * <p>与自增分成两个端点而不是共��个 delta：减法必须带 {@code AND like_count > 0}，
     * 加法不需要。合成一个就要在 SQL 里写条件套条件，可读性和可测性都变差。</p>
     */
    @Operation(summary = "原子自减点赞数", description = "计数已为 0 时不减并返回 0；内容不存在返回 2001")
    @PostMapping("/{id}/like-count/decrease")
    public Result<Integer> subLikeCount(@PathVariable("id") Long id) {
        return Result.success(contentService.subLikeCount(id));
    }

    /**
     * 只读点赞数（Day21 幂等路径用：已点赞时不能再改计数，但响应仍要带最新值）。
     */
    @Operation(summary = "只读点赞数", description = "内容不存在返回 0")
    @GetMapping("/{id}/like-count")
    public Result<Integer> getLikeCount(@PathVariable("id") Long id) {
        return Result.success(contentService.getLikeCount(id));
    }

    /**
     * 内容是否存在（Day19：弹幕挂在视频上，视频没了弹幕就是孤儿数据）。
     *
     * <p>返回 {@code false} 而不抛 2001：「不存在」对调用方是一个<b>答案</b>，
     * 由它决定要不要抛。而「调用失败」才是错误 ——
     * 两者混在一起，调用方就分不出「这个视频真没了」和「content-service 挂了」。</p>
     */
    @Operation(summary = "内容是否存在", description = "不存在返回 false，不抛异常")
    @GetMapping("/{id}/exists")
    public Result<Boolean> exists(@PathVariable("id") Long id) {
        return Result.success(contentService.exists(id));
    }

    /**
     * 内容作者 id（Day27 新增，供 interaction-service 算权限与发通知）。
     *
     * <h3>🔴 为什么不复用 {@code /stats}</h3>
     * <p>{@code /stats} 的入参是 <b>userIds</b>，返回的 {@code userId} 是<b>入参回显</b>。
     * 把它当成「按 contentId 查作者」用，会把 contentId 本身当成作者返回 ——
     * 而 contentId 是 19 位雪花 id，与任何真实 userId 都不相等，
     * 于是权限判定恒为 false，且<b>不报任何错</b>。
     * 两处「拿不到作者就判 false / 返回 null」的处理都是对的，
     * 所以这个错误可以一直藏着，直到有人发现那条权限从没生效过。
     *
     * <p><b>判据</b>：<b>语义不同的查询不能因为参数类型相同就互相顶替</b>。
     * 「查用户的统计」与「查内容的作者」返回的字段都长得像，
     * 编译器与 IDE 都不会拦，只能靠读 javadoc。
     *
     * <p>不存在返回 {@code null} 而不抛 2001，理由同 {@link #exists}：
     * 「不存在」是答案不是错误，由调用方决定怎么处理。
     */
    @Operation(summary = "内容作者ID", description = "不存在返回 null，不抛异常")
    @GetMapping("/{id}/author")
    public Result<Long> author(@PathVariable("id") Long id) {
        return Result.success(contentService.findAuthorId(id));
    }

    // ------------------------------------------------------------------
    // Day33 通道 A：异步点赞的只读入口
    // ------------------------------------------------------------------

    /**
     * 首个点赞的门禁上下文。
     *
     * <p>只读：绝不改计数。异步路径必须先过这里再落点赞行，
     * 否则被门禁拒绝的点赞会留下「已点赞但没计数」的脏行。</p>
     */
    @Operation(summary = "点赞门禁上下文",
            description = "不存在 2001、非已发布 2002；返回当前计数与作者，只读")
    @GetMapping("/{id}/like-context")
    public Result<LikeContextVO> likeContext(@PathVariable("id") Long id) {
        return Result.success(contentService.likeContext(id));
    }

    /**
     * 只读当前点赞数，<b>不带门禁</b>。
     *
     * <p>幂等分支专用：已点赞的内容后来被删，仍要按 Day21 语义返回 200。</p>
     */
    @Operation(summary = "只读实时点赞数", description = "不带门禁；内容不存在返回 0")
    @GetMapping("/{id}/live-like-count")
    public Result<Integer> liveLikeCount(@PathVariable("id") Long id) {
        return Result.success(contentService.liveLikeCount(id));
    }

    // ------------------------------------------------------------------
    // Day33 通道 C：评论计数
    // ------------------------------------------------------------------

    /**
     * 评论计数 +1（只由「根评论」调用）。
     *
     * <p>不带 status 门禁：评论是历史事实，内容下架后计数仍应保留。</p>
     */
    @Operation(summary = "评论计数+1", description = "不带状态门禁；内容不存在影响 0 行")
    @PostMapping("/{id}/comment-count/increase")
    public Result<Integer> increaseCommentCount(@PathVariable("id") Long id) {
        return Result.success(contentService.addCommentCount(id, 1));
    }

    /**
     * 评论计数 -1，计数已为 0 时不减；内容不存在抛 2001。
     */
    @Operation(summary = "评论计数-1", description = "计数已为 0 时不减；内容不存在返回 2001")
    @PostMapping("/{id}/comment-count/decrease")
    public Result<Integer> decreaseCommentCount(@PathVariable("id") Long id) {
        return Result.success(contentService.subCommentCount(id));
    }
}
