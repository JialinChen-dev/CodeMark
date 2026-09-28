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
 */
public class UserContextInterceptor implements HandlerInterceptor {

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

        return true;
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
