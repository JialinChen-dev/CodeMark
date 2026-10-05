package com.codemark.interaction.controller;

import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.interaction.dto.LikeResultVO;
import com.codemark.interaction.service.ContentLikeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 点赞接口，契约见 {@code frontend/docs/api.md} 3.1 / 3.2。
 *
 * <p>类级不挂 {@code @RequestMapping} 短前缀，每个方法写全路径：
 * 脚手架生成的 {@code /content-like} 网关路由不到（网关只映射 {@code /api/**}），
 * 路由得到但服务内无映射 → 404，还会被全局异常处理器吞成 500（api.md 0.2 点名的反模式）。</p>
 *
 * <p>Controller 只把会话翻译成参数，零业务。userId 从 {@link UserContextHolder} 取 ——
 * 走拦截器还原的可信头，<b>不接受</b>从请求参数或请求体里传userId。</p>
 */
@Tag(name = "点赞", description = "点赞 / 取消点赞 / 我的点赞状态")
@RestController
public class ContentLikeController {

    private final ContentLikeService contentLikeService;

    public ContentLikeController(ContentLikeService contentLikeService) {
        this.contentLikeService = contentLikeService;
    }

    /**
     * 3.1 点赞。已点赞时同样返回 200（幂等），响应里的 likeCount 是服务端当前值。
     */
    @Operation(summary = "点赞", description = "幂等：重复点赞返回 200 且不重复计数")
    @PostMapping("/api/interaction/likes/{contentId}")
    public Result<LikeResultVO> like(@PathVariable("contentId") Long contentId) {
        return Result.success(contentLikeService.like(contentId, UserContextHolder.getUserId()));
    }

    /**
     * 3.1 取消点赞。未点赞时同样返回 200（幂等）。
     */
    @Operation(summary = "取消点赞", description = "幂等：未点赞时返回 200 且不动计数")
    @DeleteMapping("/api/interaction/likes/{contentId}")
    public Result<LikeResultVO> unlike(@PathVariable("contentId") Long contentId) {
        return Result.success(contentLikeService.unlike(contentId, UserContextHolder.getUserId()));
    }

    /**
     * 3.2 我的点赞状态。
     */
    @Operation(summary = "我的点赞状态", description = "供列表页批量或状态不一致时兜底")
    @GetMapping("/api/interaction/likes/{contentId}")
    public Result<Map<String, Boolean>> status(@PathVariable("contentId") Long contentId) {
        boolean liked = contentLikeService.isLiked(contentId, UserContextHolder.getUserId());
        return Result.success(Map.of("liked", liked));
    }
}