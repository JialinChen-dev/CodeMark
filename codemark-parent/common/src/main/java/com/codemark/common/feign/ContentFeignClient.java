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
     * 原子自增点赞数，返回<b>自增后的最新值</b>（Day21，ADR-018 决策 B）。

     * <p>{@code delta} 参数化而不是分两个方法：SQL 是同一句 {@code SET like_count = like_count + #{delta}}，
     * 分两个方法会让同一句 SQL 出现两次，改的时候容易只改一处。</p>
     */
    @PostMapping("/internal/contents/{id}/like-count")
    Result<Integer> addLikeCount(@PathVariable("id") Long id, @RequestParam("delta") int delta);

    /**
     * 原子自减点赞数，返回自减后的值；计数已为 0 时<b>不减</b>并返回 0（Day21 防负数）。
     *
     * <p>与 {@link #addLikeCount} 分开而不是复用 delta=-1：
     * 减法必须带 {@code AND like_count > 0}，而加法不需要这个条件。
     * 合成一个方法就要在 SQL 里写 {@code AND #{delta} >= 0 OR like_count > 0} 这种
     * 「条件套条件」的表达式，可读性和可测性都变差。</p>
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
}
