package com.codemark.interaction.controller;

import com.codemark.common.feign.ContentIdCountVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.service.ContentCommentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部接口：评论计数真值（Day33 通道 C 对账用）。
 *
 * <p>口径只数根评论，与列表 total / {@code sync_counts.py} 一致。
 * 不经网关路由，外部访问不到。</p>
 */
@Tag(name = "内部接口", description = "仅供其他微服务通过服务发现调用，不经过网关路由")
@RestController
@RequestMapping("/internal/comments")
public class InternalCommentController {

    private final ContentCommentService contentCommentService;

    public InternalCommentController(ContentCommentService contentCommentService) {
        this.contentCommentService = contentCommentService;
    }

    /**
     * 批量根评论数。
     *
     * <p>每个入参都返回一项，没有评论的为 0 —— 调用方只信完整列表。</p>
     */
    @Operation(summary = "批量根评论数", description = "只数 parent_id=0 且 status=0；每个入参都返回一项")
    @GetMapping("/counts")
    public Result<List<ContentIdCountVO>> counts(
            @RequestParam("contentIds") List<Long> contentIds) {
        return Result.success(contentCommentService.countComments(contentIds));
    }
}
