package com.codemark.common.feign;

import com.codemark.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * content-service 的内部接口客户端（user-service 组装个人主页统计用）。
 *
 * <p>与 {@link UserFeignClient} 同一套约定：只声明契约，<b>不带 fallback</b>。
 * 降级策略放在调用方（Service）的 try-catch 里，不放注解 ——
 * 注解里的 fallback 会把「统计挂了返回 0」这个业务决策藏进框架配置，
 * 读代码的人看不见，改的时候也想不到。</p>
 */
@FeignClient(name = "content-service")
public interface ContentFeignClient {

    /**
     * 批量查用户的已发布内容统计（content-service {@code /internal/contents/stats}）。
     *
     * <p>单个用户也走批量接口：将来列表页要一次显示多个作者的统计时不用改契约，
     * 而且一次网络往返的成本和查一个人几乎一样。</p>
     */
    @GetMapping("/internal/contents/stats")
    Result<List<ContentStatsVO>> getStats(@RequestParam("userIds") List<Long> userIds);

    /**
     * 点赞一次：内容侧做「仅已发布可赞」的门禁、计数 +1，并回读最新计数与作者（Day21 + 决策 4）。
     *
     * <p>门禁与计数在同一条 UPDATE 里，不是「先查状态再加计数」——
     * 后者两步之间的窗口会让刚被下架的内容依然涨计数。</p>
     *
     * <p>失败语义由内容侧决定：内容不存在 → 2001（404）；存在但非已发布 → 2002（403）。
     * 调用方用 {@code unwrap} 还原成对应异常即可，不要在这里解析。</p>
     */
    @PostMapping("/internal/contents/{id}/like")
    Result<ContentLikeOutcomeVO> like(@PathVariable("id") Long id);

    /**
     * 原子自减点赞数，返回自减后的值；计数已为 0 时<b>不减</b>并返回 0（Day21 防负数）。
     *
     * <p>与 {@link #like} 的加法<b>刻意不对称</b>：加法带 {@code status = 1} 门禁
     * （不可见内容不许被点赞），减法<b>绝不能</b>带 ——
     * 否则内容一旦下架，用户就撤销不了自己原来的赞。</p>
     */
    @PostMapping("/internal/contents/{id}/like-count/decrease")
    Result<Integer> subLikeCount(@PathVariable("id") Long id);

    /**
     * 只读当前点赞数（Day21 幂等路径需要：已点赞时不能再改计数，但响应仍要带最新值）。
     */
    @GetMapping("/internal/contents/{id}/like-count")
    Result<Integer> getLikeCount(@PathVariable("id") Long id);

    /**
     * 内容是否存在（Day19 契约 3.6/ 3.7 要求「内容不存在」返回 2001）。
     *
     * <p>为什么互动服务要问内容服务「这个视频有没有」：
     * 它自己没有 content 表，而弹幕挂在视频上 —— 视频被删了弹幕就成了孤儿数据。
     * <b>跨库直查等于把服务边界拆掉</b>（理由同 {@code InternalContentController} 的类注释）。</p>
     *
     * <p>⚠️ 返回 false 不是错误，只有「调用本身失败」才是 ——
     * 所以失败与「不存在」要能被区分，见 {@code InternalContentController} 的实现。</p>
     */
    @GetMapping("/internal/contents/{id}/exists")
    Result<Boolean> contentExists(@PathVariable("id") Long id);

    /**
     * 内容作者 id（Day27）。内容不存在返回 {@code null}（不是 404）。
     *
     * <h3>🔴 不要用 {@link #getStats} 顶替这条</h3>
     * <p>{@code getStats} 的入参是 <b>userIds</b>，口径是「这些<b>用户</b>各有多少
     * 已发布内容」，它返回的 {@code userId} 是<b>入参回显</b>。
     * 把 contentId 传进去，拿回来的是 contentId 自己被当成作者 ——
     * 而 contentId 与真实 userId 都是 19 位雪花 id，<b>数值上永远不相等</b>，
     * 于是「内容作者也能删自己评论区的评论」这条权限恒为 false。
     *
     * <p><b>它为什么能一直藏着</b>：调用侧把整个方法包在 try-catch 里且失败返回 null，
     * Service 侧「contentAuthor 为 null 必须判 false」也是对的 ——
     * <b>两处都正确地处理了「拿不到作者」，没有一处会报错</b>。
     * 正确处理「异常输入」的代码，恰好把「输入本身就是错的」这件事盖住了。
     *
     * <p><b>可复用的判据</b>：<b>参数类型相同不代表口径相同</b>。
     * 两个查询签名长得几乎一样、返回 VO 的字段也都是 id + 数字，
     * 于是编译器、IDE、代码评审都拦不住这个替换 —— 只有读 javadoc 能发现。
     * 引入跨服务查询时，判据要问的是「这个端点的<b>语义</b>是我要的吗」，
     * 而不是「有没有一个签名能编译通过的端点」。
     */
    @GetMapping("/internal/contents/{id}/author")
    Result<Long> findContentAuthor(@PathVariable("id") Long id);

    /**
     * 后台用户列表的内容计数（契约 4.3）。
     *
     * <p>⚠️ 口径是「该作者名下的<b>全部</b>内容」，含待审核与已下架，
     * 与 {@link #getStats} 的「已发布」口径<b>刻意不同</b>。
     * 两者不能互相复用：复用会让后台列表里的数字悄悄变小。</p>
     *
     * <p>为什么跨库走 content-service 而不是 user-service 自己查：
     * 数据所有权在谁手里，跨库写/读就走谁的内部接口。
     * user-service 根本没有 content 表，直连 user_db 之外的库等于把服务边界拆掉。</p>
     *
     * <p>没有内容的用户<b>不出现</b>在结果里（不是 contentCount=0 的行），
     * 调用方要 {@code getOrDefault(id, 0)} 补齐。</p>
     */
    @GetMapping("/internal/contents/count-by-users")
    Result<List<ContentCountRow>> countByUserIds(@RequestParam("userIds") List<Long> userIds);

    // ------------------------------------------------------------------
    // Day33：异步点赞的只读入口 + 评论计数
    // ------------------------------------------------------------------

    /**
     * 点赞门禁上下文（不存在 2001 / 非已发布 2002）。
     *
     * <p>异步路径用它替代 {@link #like} 做门禁：{@code like} 会直接改计数，
     * 而门禁必须在落点赞行之前完成。</p>
     */
    @GetMapping("/internal/contents/{id}/like-context")
    Result<LikeContextVO> likeContext(@PathVariable("id") Long id);

    /**
     * 只读实时点赞数，<b>不带门禁</b>；内容不存在返回 0。
     *
     * <p>幂等分支（已点赞再点）用它：不能因为内容后来被删就把 200 变成 2001。</p>
     */
    @GetMapping("/internal/contents/{id}/live-like-count")
    Result<Integer> getLiveLikeCount(@PathVariable("id") Long id);

    /**
     * 评论计数 +1（只由根评论调用）。
     *
     * <p>⚠️ 与 {@link #like} 不对称：<b>不带 status 门禁</b>。
     * 评论是已经发生的事实，内容下架后计数仍应保留。</p>
     */
    @PostMapping("/internal/contents/{id}/comment-count/increase")
    Result<Integer> increaseCommentCount(@PathVariable("id") Long id);

    /** 评论计数 -1；计数已为 0 时不减，内容不存在返回 2001 */
    @PostMapping("/internal/contents/{id}/comment-count/decrease")
    Result<Integer> decreaseCommentCount(@PathVariable("id") Long id);
}
