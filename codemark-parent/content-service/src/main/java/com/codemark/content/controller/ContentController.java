package com.codemark.content.controller;

import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContext;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.content.dto.ContentCreateDTO;
import com.codemark.content.dto.ContentListQuery;
import com.codemark.content.dto.PageParams;
import com.codemark.content.service.ContentService;
import com.codemark.content.vo.ContentBriefVO;
import com.codemark.content.vo.ContentDetailVO;
import com.codemark.content.vo.ContentPublishVO;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内容接口，契约见 {@code frontend/docs/api.md} 第 2 节。
 *
 * <p>类级不挂 {@code @RequestMapping} 短前缀，每个方法写全路径：
 * 网关按 {@code Path=/api/content/**} 路由，服务内映射必须与契约一字不差，
 * 否则路由得到、映射不存在 → 404，还会被全局异常处理器吞成 500，极难排查
 * （api.md 0.2 点名的反模式）。</p>
 *
 * <p>Controller 只做两件事：把会话翻译成参数（UserContext → 传参）、
 * 把 String 查询参数交给归一化器，零业务。userId 用显式参数传给写路径，
 * 详情传整个 {@link UserContext}（可能为 null —— 公开路径身份可选），
 * 让 Service 的可见性判断可单测。</p>
 */
@RestController
public class ContentController {

    private final ContentService contentService;

    public ContentController(ContentService contentService) {
        this.contentService = contentService;
    }

    /**
     * 2.5 发布内容。登录态接口：白名单只放行 GET 列表/详情，POST 一律要求 X-User-Id。
     */
    @PostMapping("/api/content/contents")
    public Result<ContentPublishVO> publish(@Valid @RequestBody ContentCreateDTO dto) {
        return Result.success(contentService.publish(UserContextHolder.getUserId(), dto));
    }

    /**
     * 2.2 内容列表（公开接口）。page/size/type/tagId/sort 全部 String 接参，
     * 由 PageParams / ContentListQuery 统一归一化：非法值当未传，绝不 400。
     * 注解必须显式写参数名 —— 本项目未开 -parameters 编译开关，
     * Spring 6.1 不再从字节码推断，漏写 = 运行期 500（已踩）。
     */
    @GetMapping("/api/content/contents")
    public Result<PageVO<ContentBriefVO>> list(@RequestParam(name = "page", required = false) String page,
                                               @RequestParam(name = "size", required = false) String size,
                                               @RequestParam(name = "type", required = false) String type,
                                               @RequestParam(name = "tagId", required = false) String tagId,
                                               @RequestParam(name = "sort", required = false) String sort) {
        return Result.success(contentService.listBriefs(
                PageParams.of(page, size), ContentListQuery.of(type, tagId, sort)));
    }

    /**
     * 2.3 内容详情（公开接口，身份可选）。requester 为 null = 未登录，
     * 可见性判断（2001/2002）在 Service 卫语句里。
     */
    @GetMapping("/api/content/contents/{contentId}")
    public Result<ContentDetailVO> detail(@PathVariable("contentId") Long contentId) {
        return Result.success(contentService.getDetail(contentId, UserContextHolder.get()));
    }

    /**
     * 2.10 搜索内容（公开接口，身份可选）。
     *
     * <h3>⚠️ 为什么 keyword 用 {@code required = false} 而不是默认的必填</h3>
     * <p>必填（不写 {@code required}）会让「参数完全没传」抛
     * {@code MissingServletRequestParameterException} → 400，这条对。
     * 但「传了、值是空白」能通过必填校验，契约要求那<b>也</b>是 400。
     * 两种缺参形态要凑成同一个结果，就得自己收下再判 ——
     * 所以这里 {@code required = false} + 交给 Service 的卫语句。</p>
     *
     * <p>page/size 沿用列表接口那套 String 接参归一化：
     * 非法值当未传，绝不 400（契约 0.3 只要求 keyword 必填）。</p>
     */
    @GetMapping("/api/content/contents/search")
    public Result<PageVO<ContentBriefVO>> search(@RequestParam(name = "keyword", required = false) String keyword,
                                                 @RequestParam(name = "page", required = false) String page,
                                                 @RequestParam(name = "size", required = false) String size) {
        return Result.success(contentService.searchBriefs(PageParams.of(page, size), keyword));
    }
}
