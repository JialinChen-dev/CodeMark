package com.codemark.common.config;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.PublicPaths;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.utils.UserContext;
import com.codemark.common.utils.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.util.StringUtils;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.ArrayList;
import java.util.List;

/**
 * 下游服务的用户上下文拦截器：把网关注入的可信头还原成 {@link UserContext}。
 *
 * <p>放行判定自己问 {@link PublicPaths}，不再依赖 WebConfig 的 excludePathPatterns ——
 * 那种写法只认路径不认方法，会导致 POST /api/content/contents（发布内容）
 * 在服务内也被放行，只靠网关那道门挡着。现在服务内独立按「方法 + 路径」判定，
 * 绕过网关直连时写操作照样进不来。</p>
 *
 * <p>信任模型：这些头只应该由网关写入。本拦截器做的是「防御性读取」——
 * 业务服务不映射公网端口时外部直连不到，但容器内部互调、以及将来任何配置漂移
 * 都可能让伪造头进来，所以私有路径缺头、非数字一律拒绝，不做静默放行。
 * 公开路径（PublicPaths 命中）则是「身份可选」：有可信头就还原上下文供业务
 * 做可见性判断（如作者本人看待审核稿），没头或坏头按匿名放行 —— 不能因身份
 * 问题拒绝匿名浏览。</p>
 *
 * <p>roles 只是提示值：管理员路径在网关已查库复核过（X-Roles-Verified=true），
 * 其余场景要走权限判断时仍应查库，不能只信头。</p>
 *
 * <h3>⚠️ 本类同时是后台路径的<b>第二道门</b></h3>
 * <p>{@code /api/admin/**} 要求「verified=true 且 roles 含 admin」，
 * 两条都满足才放行，判据与理由见 {@link #assertAdminIfAdminPath}。</p>
 */
public class UserContextInterceptor implements HandlerInterceptor {

    /**
     * 后台管理路径的匹配模式（契约 4.x）。
     *
     * <p>用 {@link AntPathMatcher} 而不是 {@code contains}/{@code startsWith}：
     * 后者会放过 {@code /api/administrator/users} 这种路径 ——
     * 只要字符串里含 {@code /api/admin} 就被当管理员接口。</p>
     */
    private static final String ADMIN_PATH_PATTERN = "/api/admin/**";

    private static final AntPathMatcher ADMIN_PATH_MATCHER = new AntPathMatcher();

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) {
        String uri = StringUtils.cleanPath(request.getRequestURI());
        boolean isPublic = PublicPaths.isPublic(request.getMethod(), uri);
        String rawUserId = request.getHeader(AuthHeaders.X_USER_ID);

        // 公开路径是「身份可选」：有可信头就还原上下文（作者本人查看待审核内容
        // 靠它判定），没有头就当匿名放行。在此之前公开路径直接 return true，
        // 连带把带身份的请求也拒之门外，作者本人反而看不了自己的待审核稿。
        if (rawUserId == null || rawUserId.isBlank()) {
            if (isPublic) {
                return true;
            }
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        Long parsedUserId;
        try {
            parsedUserId = Long.valueOf(rawUserId.trim());
        } catch (NumberFormatException e) {
            if (isPublic) {
                // 公开路径上坏身份头按匿名处理：首页是最公开的面孔，
                // 不能因为网关/代理传了垃圾头就 401 整站
                return true;
            }
            throw new BusinessException(ErrorCode.TOKEN_INVALID);
        }

        UserContext ctx = new UserContext();
        ctx.setUserid(parsedUserId);
        ctx.setRoles(parseRoles(request.getHeader(AuthHeaders.X_USER_ROLES)));
        UserContextHolder.set(ctx);

        // ---- 第二道门：/api/admin/** 必须是「查库验证过的 admin」----
        //
        // ⚠️ 这道门为什么放在拦截器而不是每个 Controller：
        // 放拦截器才覆盖所有服务，而「某个后台 Controller 忘了判角色」
        // 不会被任何已有测试发现 —— 网关测试不过网关，
        // MockMvc 不过网关，缺的这道门在测试里是<b>完全隐形</b>的。
        // 换句话说：逐个 Controller 加判定，少写一个就是一个静默的越权漏洞。
        assertAdminIfAdminPath(request, uri, ctx);

        return true;
    }

    /**
     * 管理员路径的二次判定。
     *
     * <h3>⚠️ 先判 {@code X-Roles-Verified} 再判 roles，顺序不能反</h3>
     * <p>{@code X-Roles-Verified} 的含义是「这些角色是<b>查库核对过的</b>」。
     * 网关只在 {@code /api/admin/**} 上查库，普通路径是 {@code false}。</p>
     *
     * <p>所以判据是<b>两者都要</b>：verified 为 true（角色可信）+ roles 含 admin
     * （这个人确实是管理员）。缺任何一条都拒绝 —— fail-close。</p>
     *
     * <p>为什么顺序是「先 verified 后 roles」：如果先看 roles，
     * 一个 {@code X-Roles-Verified=false} 但 roles 里写着 admin 的请求
     * 就会通过 —— 而那些角色只是 token 声明，<b>没经过查库</b>。
     * 降权后的旧 token 声明里仍然是 admin，
     * 先看 roles 等于放行了一个权限已被撤销的请求。</p>
     */
    private void assertAdminIfAdminPath(HttpServletRequest request, String uri, UserContext ctx) {
        if (!ADMIN_PATH_MATCHER.match(ADMIN_PATH_PATTERN, uri)) {
            return;
        }
        String verified = request.getHeader(AuthHeaders.X_ROLES_VERIFIED);
        if (!Boolean.parseBoolean(verified)) {
            // 不打 debug 也不打 warn：网关对普通路径一律写 false，
            // 真正该警惕的是「有人伪造了 verified=true」，那是另一条路径的事。
            throw new BusinessException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
        if (ctx.getRoles() == null || !ctx.getRoles().contains(AuthHeaders.ROLE_ADMIN)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "需要管理员权限");
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request,
                                HttpServletResponse response,
                                Object handler,
                                Exception ex) {
        // 必须清理：Tomcat 线程复用会把上一个用户带给下一个请求
        UserContextHolder.clear();
    }

    private List<String> parseRoles(String header) {
        if (header == null || header.isBlank()) {
            return new ArrayList<>();
        }
        List<String> roles = new ArrayList<>();
        for (String role : header.split(",")) {
            String trimmed = role.trim();
            if (!trimmed.isEmpty()) {
                roles.add(trimmed);
            }
        }
        return roles;
    }
}
