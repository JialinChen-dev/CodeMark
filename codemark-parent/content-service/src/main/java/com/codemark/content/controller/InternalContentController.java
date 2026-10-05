package com.codemark.content.controller;

import com.codemark.common.feign.ContentStatsVO;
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
     * 原子自增点赞数，返回自增后的最新值（Day21）。
     *
     * <p>{@code delta} 放在查询参数而不是请求体：这是一次纯粹的计数变更，
     * 没有需要校验的字段，POST + query param 最省事，也避免为它建一个只含一个
     * 整数字段的 DTO。</p>
     */
    @Operation(summary = "原子自增点赞数", description = "SQL 内做加法，返回自增后的值；内容不存在返回 2001")
    @PostMapping("/{id}/like-count")
    public Result<Integer> addLikeCount(@PathVariable("id") Long id,
                                        @RequestParam("delta") int delta) {
        return Result.success(contentService.addLikeCount(id, delta));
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
}
