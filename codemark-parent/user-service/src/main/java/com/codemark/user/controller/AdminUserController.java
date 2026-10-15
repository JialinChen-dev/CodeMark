package com.codemark.user.controller;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.user.dto.AdminUserPageParams;
import com.codemark.user.dto.AdminUserStatusDTO;
import com.codemark.user.dto.AdminUserVO;
import com.codemark.user.service.UserAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 后台用户管理接口（Day24，契约 4.3 / 4.4）。
 *
 * <h3>⚠️ 类级不挂 {@code @RequestMapping}</h3>
 * <p>方法写全路径。理由与 {@code ContentCommentController} 一致：
 * 网关按 {@code Path=/api/user/**} 路由，服务内映射必须与契约一字不差，
 * 否则 404 被全局异常处理器吞成 500，看不出是路径写错。
 * 本项目已因此栽过三次（Day19/21/22），这里是第四次的机会。</p>
 *
 * <h3>两道门</h3>
 * <p>第一道在网关（{@code /api/admin/**} 查库判 admin，fail-close），
 * 第二道在 {@code UserContextInterceptor}
 * （{@code X-Roles-Verified=true} + admin 角色）。</p>
 *
 * <p>本类<b>不重复判角色</b>，只把 operatorId 从可信头取出来 ——
 * 第二道门放在拦截器而不是每个 Controller，理由是<b>少写一道门不会被任何已有测试发现</b>
 * （网关测试不过网关，MockMvc 不过网关）。</p>
 */
@Tag(name = "后台-用户管理")
@RestController
public class AdminUserController {

    private final UserAdminService userAdminService;

    public AdminUserController(UserAdminService userAdminService) {
        this.userAdminService = userAdminService;
    }

    /**
     * 用户列表（契约 4.3）。
     *
     * <p>分页参数用 {@code Long} 接而不是 {@code int}：
     * {@code ?page=abc} 接成 int 会抛 MethodArgumentTypeMismatchException → 400，
     * 而契约 0.6 要求「非法值当未传」。归一化交给
     * {@link AdminUserPageParams}，Controller 只负责「哪些字段是入参」。</p>
     *
     * <p>⚠️ {@code status} 不传 = <b>不筛选（全部）</b>，
     * 与 4.1 审核队列默认「只看待审核」刻意不同：
     * 审核队列天然只关心待办，用户列表没有这种语义，默认当然是全部。</p>
     */
    @Operation(summary = "后台用户列表",
            description = "status 不传或 all = 不筛选；keyword 按用户名/昵称模糊匹配")
    @GetMapping("/api/admin/users")
    public Result<PageVO<AdminUserVO>> list(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", required = false) Long page,
            @RequestParam(name = "size", required = false) Long size) {
        return Result.success(userAdminService.page(AdminUserPageParams.of(keyword, status, page, size)));
    }

    /**
     * 启用 / 禁用用户（契约 4.4）。
     *
     * <p>⚠️ {@code operatorId} <b>只从可信头取</b>，
     * 请求体里带这个字段会被 Jackson 忽略（{@link AdminUserStatusDTO} 上没有它）——
     * 这比「解析出来后校验」更好：契约里根本没有这个字段，
     * 伪造者在读文档时就不会想到它。</p>
     */
    @Operation(summary = "启用/禁用用户",
            description = "status: 0 正常 / 1 禁用（契约语义，与库里的值方向相反）")
    @PutMapping("/api/admin/users/{id}/status")
    public Result<AdminUserStatusDTO> setStatus(
            @PathVariable("id") Long userId,
            @RequestBody AdminUserStatusDTO request) {
        // Integer → Byte 的转换必须在这里显式做，且 null 要单独处理。
        // 直接传 request.getStatus() 编译不过（Integer 与 Byte 不同），
        // 而写成 byteValue() 更危险：它在 null 时抛 NPE，
        // 表现为 500 而不是 400 —— 而「没传 status」恰恰是用户最容易犯的错。
        Integer reqStatus = request.getStatus();
        Byte status = reqStatus == null ? null : reqStatus.byteValue();
        return Result.success(userAdminService.setStatus(userId, status, currentUserId()));
    }

    /**
     * 取操作人 id。
     *
     * <p>拿不到就抛 401 而非传 null：审计表的 {@code operator_id} 允许为 null 的话，
     * 「这次改动是谁做的」就永远答不出来，
     * 而事后无法解释的操作记录比操作失败更严重。</p>
     */
    private Long currentUserId() {
        Long id = UserContextHolder.getUserId();
        if (id == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return id;
    }
}
