package com.codemark.interaction.controller;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.CommentCreateDTO;
import com.codemark.interaction.dto.CommentVO;
import com.codemark.interaction.service.ContentCommentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.codemark.interaction.entity.ContentComment;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 评论接口，契约见 {@code frontend/docs/api.md} 第 3.3–3.5。
 *
 * <p><b>类级不挂 {@code @RequestMapping} 短前缀，每个方法写全路径</b>。
 * 网关按 {@code Path=/api/interaction/**} 路由，服务内映射必须与契约一字不差，
 * 否则路由得到、映射不存在 → 404，还会被全局异常处理器吞成 500，极难排查
 * （api.md 0.2 点名的反模式，Day19/21/22 已犯三次）。</p>
 *
 * <p>本文件此前挂的是 {@code @RequestMapping("/content-comment")} ——
 * 网关不会去掉这个前缀，于是所有路径都对不上。
 * {@code ContentCommentControllerIntegrationTest} 里有一条用例专门钉死它。</p>
 *
 * <p>Controller 只做两件事：把会话翻译成参数、把请求体交给 Service。
 * <b>零业务</b> —— 折叠、权限、幂等全在 Service 里，才可单测。</p>
 *
 * <p>分页参数刻意用 {@code Long} 接而不是 {@code int}：
 * {@code ?page=abc} 接成 int 会抛 MethodArgumentTypeMismatchException → 400，
 * 而契约 0.6 要求「非法值当未传」（见 CommentPageParams）。</p>
 */
@Tag(name = "评论", description = "3.3–3.5 评论列表 / 发表评论 / 删除评论")
@RestController
public class ContentCommentController {

    private final ContentCommentService commentService;
    private final ContentFeignClient contentFeignClient;

    public ContentCommentController(ContentCommentService commentService,
                                    ContentFeignClient contentFeignClient) {
        this.commentService = commentService;
        this.contentFeignClient = contentFeignClient;
    }

    /**
     * 3.3 评论列表。
     *
     * <p>{@code parentId} 不传或 0 = 根评论（分页对象是根评论）；
     * 传值 = 查某根评论下的回复。
     *
     * <p>⚠️ 必须显式写参数名：本项目未开 {@code -parameters} 编译开关，
     * Spring 6.1 不再从字节码推断参数名，漏写 = 运行期 500（Day13 已踩）。</p>
     */
    @Operation(summary = "评论列表", description = "分页对象是根评论；parentId 传值则查该根下的回复")
    @GetMapping("/api/interaction/comments")
    public Result<PageVO<CommentVO>> list(
            @RequestParam("contentId") Long contentId,
            @RequestParam(value = "parentId", required = false) Long parentId,
            @RequestParam(value = "page", required = false) Long page,
            @RequestParam(value = "size", required = false) Long size) {
        return Result.success(commentService.list(contentId, parentId, page, size));
    }

    /**
     * 3.4 发表评论。
     *
     * <p>响应与 3.3 列表<b>同一个类型</b> {@link CommentVO}，且由 Service 组装。
     * Controller 不再自己转 VO —— 它曾有一份独立的 toVO，漏填
     * {@code replyUserNickname}，导致「列表里回复 @某人 正常，
     * 但用户刚发的那条看不出在回复谁」。</p>
     */
    @Operation(summary = "发表评论", description = "两层折叠：parentId 若本身是回复，会归一到它的根评论")
    @PostMapping("/api/interaction/comments")
    public Result<CommentVO> create(@RequestHeader("X-User-Id") Long userId,
                                    @Valid @RequestBody CommentCreateDTO dto) {
        return Result.success(commentService.create(userId, dto));
    }

    /**
     * 3.5 删除评论（逻辑删除）。
     *
     * <p>{@code contentId} 必须由前端带上来：服务端要靠它去 content-service 查内容作者，
     * 用来实现「内容作者也能删自己评论区的评论」这条权限。
     * 只凭 commentId 就要反查全部内容，代价高且没意义。</p>
     */
    @Operation(summary = "删除评论", description = "逻辑删除；权限：评论作者 / 内容作者 / 管理员")
    @DeleteMapping("/api/interaction/comments/{commentId}")
    public Result<Void> delete(@PathVariable("commentId") Long commentId,
                               @RequestParam("contentId") Long contentId,
                               @RequestHeader(AuthHeaders.X_USER_ID) Long userId,
                               @RequestHeader(value = AuthHeaders.X_USER_ROLES, required = false) String roles) {
        commentService.delete(userId, commentId, resolveContentAuthor(contentId), isAdmin(roles));
        return Result.success();
    }

    /**
     * 内容作者 id。查不到就返回 {@code null} —— Service 里会显式判 null，
     * 「用 null 冒充作者」是这条链路上最容易埋的洞。
     *
     * <h3>🔴 这里原先调的是 {@code getStats(contentId)}，口径是错的</h3>
     * <p>{@code getStats} 的入参是 <b>userIds</b>，返回的 {@code userId} 是<b>入参回显</b>。
     * 传 contentId 进去，等于把「内容 id」当成「用户 id」去查这个用户有几条内容，
     * 再把回显出来的 contentId 当成内容作者返回 ——
     * 而 contentId 与真实 userId 都是 19 位雪花 id，<b>数值上永远不相等</b>，
     * 于是「内容作者也能删自己评论区评论」这条权限<b>恒为 false</b>。
     *
     * <p><b>为什么没人发现</b>：本方法整体被 try-catch 包着且失败返回 null，
     * 而 {@code canDelete} 里「contentAuthor 为 null 必须判 false」也是对的 ——
     * <b>两处都在正确处理「拿不到作者」，没有一处会抛错</b>。
     * 正确处理异常输入的代码，恰好把「输入本身就是错的」这件事盖住了。
     *
     * <p><b>可复用的判据</b>：<b>参数类型相同不代表口径相同</b>。
     * 「查用户的统计」和「查内容的作者」返回的字段都长得像（id + 数字），
     * 编译器与 IDE 都不会拦这个替换。新加跨服务查询时要问的是
     * 「这个端点的<b>语义</b>是我要的吗」，而不是「有没有一个能编译通过的端点」。
     */
    private Long resolveContentAuthor(Long contentId) {
        try {
            var result = contentFeignClient.findContentAuthor(contentId);
            if (result == null || !result.isSuccess()) {
                return null;
            }
            return result.getData();
        } catch (Exception e) {
            // 旁路数据源挂掉不该让删除失败 —— 最坏情况是内容作者删不了，
            // 但评论作者和管理员仍然可以。降级比报错好。
            return null;
        }
    }

    /**
     * 角色头里有没有 admin。
     *
     * <h3>⚠️ 这里原来读的是 {@code X-User-Role}（单数），而网关写的是
     * {@code X-User-Roles}（复数，逗号分隔）</h3>
     * <p>{@link AuthHeaders} 里只有 {@code X_USER_ROLES} 一个常量；
     * 单数版本仅作为 {@code FORGEABLE_HEADERS} 里一个「待清除的伪造变体」存在。
     * 于是这个参数<b>永远为 null</b>，管理员那条权限形同虚设 ——
     * 而且不报错：Service 抛 3008，管理员看到的是「评论不存在」，
     * 不会想到是权限判定从来没生效过。</p>
     *
     * <p>头名字面量<b>刻意不硬编码</b>，用 {@link AuthHeaders} 常量：
     * 这类「写错一个字母就静默失效」的地方，编译期能挡住是最便宜的防线。
     * 头名在 {@code @RequestHeader} 注解上是字符串常量，编译器不检查，
     * 只能靠不写字符串来防。</p>
     *
     * <p>用 {@code contains} 而不是 {@code equals}：网关把多个角色
     * 拼成 {@code "user,admin"}，精确相等永远不成立。
     * 这里用逗号切分再比对，避免 {@code "administrator"} 这类
     * 包含 admin 子串的角色被误判成管理员。</p>
     */
    private boolean isAdmin(String roles) {
        if (roles == null || roles.isBlank()) {
            return false;
        }
        for (String role : roles.split(",")) {
            if (AuthHeaders.ROLE_ADMIN.equals(role.trim())) {
                return true;
            }
        }
        return false;
    }
}
