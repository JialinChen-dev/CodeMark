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
     *
     * <p>为什么返回最新值而不是让调用方再查一次：契约 3.1 要求响应里带最新计数，
     * 而「+1 完再 SELECT」在并发下读到的可能已经又被别人加过。
     * 让被调方在同一句 SQL 里完成加法并回读，调用方拿到的就是那一刻的真实值。</p>
     *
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
}
