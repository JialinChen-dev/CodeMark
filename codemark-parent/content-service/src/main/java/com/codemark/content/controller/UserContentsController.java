package com.codemark.content.controller;

import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.content.dto.MineContentsQuery;
import com.codemark.content.dto.PageParams;
import com.codemark.content.service.ContentService;
import com.codemark.content.vo.ContentBriefVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 契约 1.9「我的内容列表」：{@code GET /api/user/contents}。
 *
 * <p><b>为什么它不在 {@link ContentController} 里</b>：那个类的全部映射都在
 * {@code /api/content/**} 下，塞一条 {@code /api/user/**} 进去，类的路径契约就破了 ——
 * 读代码的人没法再从类判断「这个 Controller 服务哪段路径」。
 * 路径属用户域、语义属内容域，这是契约跨服务说明里「建议由网关改写到 content-service」
 * 的直接后果：接受这个不一致，但把它隔离在一个类里，不让不一致扩散。</p>
 *
 * <p><b>登录要求由业务决定，不由白名单决定</b>：这个路径在 {@code PublicPaths} 里是
 * GET 公开的（看别人的主页不需要登录），但「不传 userId」时必须在业务层抛 401。
 * 所以这里拿到的 {@code UserContext} 可能是 null —— 那是合法的匿名访问，
 * 不是配置漂移，判定交给 {@link MineContentsQuery#resolve}。</p>
 */
@RestController
@Tag(name = "个人主页内容列表")
public class UserContentsController {

    private final ContentService contentService;

    public UserContentsController(ContentService contentService) {
        this.contentService = contentService;
    }

    /**
     * 1.9 我的内容列表。四个参数全部 String 接参：page/size 交给 {@link PageParams}
     * 归一化（非法当未传），userId/status 交给 {@link MineContentsQuery} 判定
     * （主体参数非法是 400，不能当未传 —— 见该类的 Javadoc）。
     *
     * <p>注解必须显式写参数名：本项目不是 spring-boot-starter-parent 的子工程，
     * 省略名字会依赖 {@code -parameters} 编译开关，漏写即运行期 500（已踩）。</p>
     */
    @GetMapping("/api/user/contents")
    @Operation(summary = "我的内容列表",
            description = "不传 userId = 看自己（要求登录）；传别人的 userId = 只给已发布（可不登录）")
    public Result<PageVO<ContentBriefVO>> mineContents(
            @RequestParam(name = "page", required = false) String page,
            @RequestParam(name = "size", required = false) String size,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "userId", required = false) String userId) {
        return Result.success(contentService.pageMineContents(
                PageParams.of(page, size),
                MineContentsQuery.resolve(UserContextHolder.get(), userId, status)));
    }
}
