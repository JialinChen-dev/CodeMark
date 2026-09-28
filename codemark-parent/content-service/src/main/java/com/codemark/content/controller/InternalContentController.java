package com.codemark.content.controller;

import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.Result;
import com.codemark.content.service.ContentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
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
}
