package com.codemark.content.controller;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.content.dto.AdminContentQuery;
import com.codemark.content.dto.ContentReviewRequest;
import com.codemark.content.dto.PageParams;
import com.codemark.content.service.ContentReviewService;
import com.codemark.content.service.ContentService;
import com.codemark.content.vo.ContentBriefVO;
import com.codemark.content.vo.ContentReviewVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台内容审核接口（Day24，契约 4.1 / 4.2）。
 *
 * <h3>⚠️ 类级不挂 {@code @RequestMapping}</h3>
 * <p>方法写全路径。理由与 {@code ContentCommentController} 的 Javadoc 一样：
 * 网关按 {@code Path=/api/content/**} 路由，服务内映射必须与契约一字不差，
 * 否则 404 被全局异常处理器吞成 500，看不出是路径写错。
 * 这个项目已经因此栽过三次（Day19/21/22）。</p>
 *
 * <h3>两道门</h3>
 * <p>第一道在网关（{@code /api/admin/**} 查库判 admin，fail-close），
 * 第二道在 {@code UserContextInterceptor}（{@code X-Roles-Verified=true} + admin）。
 * 本类<b>不重复判角色</b>，只把 operatorId 从可信头取出来。</p>
 */
@Tag(name = "后台-内容审核", description = "api.md 4.1 / 4.2")
@RestController
public class AdminContentController {

    private final ContentService contentService;
    private final ContentReviewService reviewService;

    public AdminContentController(ContentService contentService,
                                  ContentReviewService reviewService) {
        this.contentService = contentService;
        this.reviewService = reviewService;
    }

    /**
     * 审核列表（契约 4.1）。
     *
     * <p>⚠️ {@code status} 用 {@code String} 接而不是 {@code Byte}：
     * 它要能接 {@code "all"}，用 Byte 会在参数绑定阶段就抛 400，
     * 根本到不了归一化逻辑。契约里这个字段是「int 或 all」的混合类型，
     * 接参类型必须跟着契约走。</p>
     */
    @Operation(summary = "后台内容审核列表",
            description = "status 默认 0（待审核）；all = 不筛选；keyword 按标题模糊匹配")
    @GetMapping("/api/admin/contents")
    public Result<PageVO<ContentBriefVO>> list(
            @RequestParam(name = "page", required = false) String page,
            @RequestParam(name = "size", required = false) String size,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "keyword", required = false) String keyword) {
        AdminContentQuery query = AdminContentQuery.of(keyword, status);
        return Result.success(contentService.pageAdminContents(
                PageParams.of(page, size), query));
    }

    /**
     * 审核内容（契约 4.2）。
     *
     * <p>⚠️ {@code reason} <b>不 trim</b>，原样透传给 Service ——
     * 「trim 后再判长度」这条规则属于业务，写在 Service 里；
     * Controller 只做「哪些字段是入参」这一件事。</p>
     */
    @Operation(summary = "审核内容",
            description = "status: 1 通过 / 2 下架；下架必填 reason（trim 后 ≤255）")
    @PutMapping("/api/admin/contents/{contentId}/review")
    public Result<ContentReviewVO> review(
            @PathVariable("contentId") Long contentId,
            @Valid @RequestBody ContentReviewRequest request) {
        // Service 直接返回 ContentReviewVO，Controller 不再二次包装。
        // 初版是 Service 返 Content 实体、这里 new ContentReviewVO(...) 转换 ——
        // 中间那层「只填了两个字段的假实体」已从签名上去掉（见 ContentReviewService#review）。
        return Result.success(reviewService.review(contentId, request.getStatus(),
                request.getReason(), currentUserId()));
    }

    /**
     * 取操作人 id。
     *
     * <p>拿不到就抛 401 而非传 null：审计表的 {@code operator_id} 允许为 null 的话，
     * 「这次改动是谁做的」就永远答不出来，而事后无法解释的审核记录
     * 是比审核失败更严重的问题。</p>
     */
    private Long currentUserId() {
        Long id = UserContextHolder.getUserId();
        if (id == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return id;
    }
}
