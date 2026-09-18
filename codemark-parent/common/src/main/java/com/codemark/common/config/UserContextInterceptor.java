package com.codemark.common.config;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.utils.UserContext;
import com.codemark.common.utils.UserContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.ArrayList;
import java.util.List;

/**
 * 下游服务的用户上下文拦截器：把网关注入的可信头还原成 {@link UserContext}。
 *
 * <p>信任模型：这些头只应该由网关写入。本拦截器做的是「防御性读取」——
 * 业务服务不映射公网端口时外部直连不到，但容器内部互调、以及将来任何配置漂移
 * 都可能让伪造头进来，所以缺头、非数字一律拒绝，不做静默放行。</p>
 *
 * <p>roles 只是提示值：管理员路径在网关已查库复核过（X-Roles-Verified=true），
 * 其余场景要走权限判断时仍应查库，不能只信头。</p>
 */
public class UserContextInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request,
                             HttpServletResponse response,
                             Object handler) {
        String userId = request.getHeader(AuthHeaders.X_USER_ID);
        if (userId == null || userId.isBlank()) {
            throw new BusinessException(401, "未登录");
        }
        Long parsedUserId;
        try {
            parsedUserId = Long.valueOf(userId.trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(401, "非法用户凭证");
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
