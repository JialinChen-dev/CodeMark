package com.codemark.common.config;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.utils.UserContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 下游服务的用户上下文拦截器测试。
 *
 * <p>信任模型：它只读网关写进去的头，所以必须假设头可能是伪造的（直连场景）。
 * 关键是「缺头拒绝」和「非法值拒绝」两条，防止绕过网关直连业务服务。</p>
 */
class UserContextInterceptorTest {

    private final UserContextInterceptor interceptor = new UserContextInterceptor();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    @AfterEach
    void clearContext() {
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("从网关注入的头里还原用户上下文")
    void should_build_context_from_gateway_headers() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AuthHeaders.X_USER_ID, "1001");
        request.addHeader(AuthHeaders.X_USER_ROLES, "user,admin");

        boolean passed = interceptor.preHandle(request, response, new Object());

        assertThat(passed).isTrue();
        assertThat(UserContextHolder.getUserId()).isEqualTo(1001L);
        assertThat(UserContextHolder.get().getRoles()).containsExactly("user", "admin");
    }

    @Test
    @DisplayName("缺少用户头时拒绝（绕过网关直连也不能匿名访问）")
    void should_reject_when_user_id_header_missing() {
        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest(), response, new Object()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("未登录");
    }

    @Test
    @DisplayName("非数字的用户头拒绝，不能把脏值带进业务代码")
    void should_reject_non_numeric_user_id() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AuthHeaders.X_USER_ID, "1001 OR 1=1");

        assertThatThrownBy(() -> interceptor.preHandle(request, response, new Object()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("请求结束后必须清理 ThreadLocal，否则线程复用会串用户")
    void should_clear_context_after_completion() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(AuthHeaders.X_USER_ID, "1001");
        interceptor.preHandle(request, response, new Object());

        interceptor.afterCompletion(request, response, new Object(), null);

        assertThat(UserContextHolder.get()).isNull();
    }
}
