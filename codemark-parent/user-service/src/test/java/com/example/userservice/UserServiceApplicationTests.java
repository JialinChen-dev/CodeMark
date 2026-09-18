package com.example.userservice;

import com.codemark.common.utils.JwtUtils;
import com.codemark.user.UserServiceApplication;
import com.codemark.user.controller.InternalUserController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 启动冒烟：确认鉴权链路所需的 Bean 已装配。
 *
 * <p>比任何正确性测试都先跑：如果 JwtUtils 或者内部角色接口没被注册，
 * 后面所有「401 / 403」用例都会给出误导性结论。</p>
 *
 * <p>注：包名仍是脚手架生成的 com.example.userservice，与启动类不同包，
 * 所以必须显式指定 classes，否则报 "Unable to find a @SpringBootConfiguration"。</p>
 */
@SpringBootTest(classes = UserServiceApplication.class)
@ActiveProfiles("test")
class UserServiceApplicationTests {

    @Autowired(required = false)
    private JwtUtils jwtUtils;

    @Autowired(required = false)
    private InternalUserController internalUserController;

    @Test
    void contextLoads() {
        assertThat(jwtUtils).as("JwtUtils 必须注册，否则登录签不出 token").isNotNull();
        assertThat(internalUserController).as("内部角色接口必须注册，否则网关二次校验永远失败").isNotNull();
    }
}
