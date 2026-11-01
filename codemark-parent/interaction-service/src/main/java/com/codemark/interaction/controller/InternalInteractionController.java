package com.codemark.interaction.controller;

import com.codemark.common.feign.ContentIdCountVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.service.ContentLikeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部接口：供 content-service 填详情的 {@code liked}（api.md 2.3）。
 * 不经过网关路由；Day21 的写路径是 interaction → content，这里是反着的<b>只读</b>
 * （详情页要渲染「我点过没有」，不能靠全站计数反推），写单向、读反向，不构成循环依赖。
 */
@Tag(name = "内部接口", description = "仅供其他微服务通过服务发现调用，不经过网关路由")
@RestController
@RequestMapping("/internal/likes")
public class InternalInteractionController {

    private final ContentLikeService contentLikeService;

    public InternalInteractionController(ContentLikeService contentLikeService) {
        this.contentLikeService = contentLikeService;
    }

    /**
     * 批量查已点赞的 contentId 子集。
     *
     * <p>
     * 回子集而不是 Map&lt;id, boolean&gt;：调用方只做成员判断，
     * 没命中的 id 本来就是默认值 false，传过来只是白占带宽。
     * </p>
     *
     * <p>
     * ⚠️ {@code userId} 走查询参数<b>是这里唯一允许的例外</b>：
     * 内容详情是公开路径，请求方可能未登录，链路上没有可信头可继承
     * （网关白名单放行的路径不注入头，见 UserContextInterceptor 的信任模型）。
     * 调用方 content-service 是可信服务，且这个 userId 只用来读「这个用户点了什么」，
     * 读不到别人的隐私；真正的风险是「伪造别人的 userId 查到别人的点赞」，
     * 而本接口不经网关、外部根本到不了。
     * </p>
     */
    @Operation(summary = "批量查已点赞的内容ID", description = "返回 contentIds 中该用户已点赞的子集；空集合返回 []")
    @GetMapping("/liked-content-ids")
    public Result<List<Long>> likedContentIds(@RequestParam("userId") Long userId,
            @RequestParam("contentIds") List<Long> contentIds) {
        return Result.success(contentLikeService.listLikedContentIds(userId, contentIds));
    }

    /**
     * 批量点赞真值（Day33 对账的独立真相源）。
     *
     * <p>对账<b>不能</b>拿 {@code content.like_count} 或 Redis 顶替这里 ——
     * 那就是自己检查自己。每个入参都返回一项，无点赞行的返回 0。</p>
     */
    @Operation(summary = "批量点赞真值", description = "每个入参都返回一项；无点赞行为 0")
    @GetMapping("/counts")
    public Result<List<ContentIdCountVO>> counts(@RequestParam("contentIds") List<Long> contentIds) {
        return Result.success(contentLikeService.countLikes(contentIds));
    }
}