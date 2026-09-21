package com.codemark.gateway;

import com.codemark.common.auth.PublicPaths;
import com.codemark.common.utils.JwtUtils;
import com.codemark.gateway.config.AuthProperties;
import com.codemark.gateway.filter.AuthGlobalFilter;
import com.codemark.gateway.support.RoleVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.filter.GlobalFilter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关启动冒烟：确认鉴权过滤器真的挂上了。
 *
 * <p>这是所有鉴权测试之前的那一步 —— 过滤器没生效时，
 * 「过期 token 返回 401」这类用例会给出完全错误的结论。</p>
 */
@SpringBootTest
class GatewayApplicationTests {

    @Autowired(required = false)
    private AuthGlobalFilter authGlobalFilter;

    @Autowired(required = false)
    private AuthProperties authProperties;

    @Autowired(required = false)
    private JwtUtils jwtUtils;

    @Autowired(required = false)
    private RoleVerifier roleVerifier;

    @Test
    void contextLoads() {
        assertThat(authGlobalFilter).as("全局鉴权过滤器必须注册").isNotNull();
        assertThat(authGlobalFilter).isInstanceOf(GlobalFilter.class);
        assertThat(jwtUtils).as("JwtUtils 必须注册").isNotNull();
        assertThat(roleVerifier).as("角色二次校验器必须注册").isNotNull();
        assertThat(authProperties).isNotNull();
        // 公开路径由 common 的 PublicPaths 单一事实源决定，网关 yml 不再配置白名单
        assertThat(PublicPaths.isPublic("POST", "/api/user/login"))
                .as("登录路径必须公开，否则前端无法登录").isTrue();
        assertThat(authProperties.getAdminPaths()).as("管理员路径必须配置，否则高危接口无人校验").isNotEmpty();
    }
}
