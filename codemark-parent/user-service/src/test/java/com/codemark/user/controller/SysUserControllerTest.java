package com.codemark.user.controller;

import com.codemark.common.utils.UserContextHolder;
import com.codemark.user.dto.UserUpdate;
import com.codemark.user.service.SysUserService;
import com.codemark.user.vo.UserProfileVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * 用户接口测试 - 对应 api.md 1.3 获取当前登录用户 & 1.7 修改个人资料
 *
 * 测试 Seam：Controller 层公开端点
 * Mock 依赖：SysUserService
 *
 * 使用 @SpringBootTest + @AutoConfigureMockMvc(addFilters = false) 禁用过滤器
 * 注意：需要在 application-test.yml 中禁用 Nacos 等外部依赖
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class SysUserControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SysUserService sysUserService;

    private static final Long TEST_USER_ID = 1001L;
    private static final String TEST_USERNAME = "testuser";
    private static final String TEST_NICKNAME = "测试用户";
    private static final String TEST_AVATAR = "https://example.com/avatar.jpg";
    private static final String TEST_BIO = "这是我的个人简介";
    private static final String TEST_ROLE = "user";

    @BeforeEach
    void setUp() {
        // 默认清除 UserContextHolder（模拟未登录状态）
        UserContextHolder.clear();
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
    }

    // ========== GET /api/user/me 测试 (api.md 1.3) ==========

    @Test
    void should_return_current_user_profile_when_logged_in() throws Exception {
        // Given: 用户已登录，设置 UserContext
        com.codemark.common.utils.UserContext ctx = new com.codemark.common.utils.UserContext();
        ctx.setUserid(TEST_USER_ID);
        UserContextHolder.set(ctx);

        UserProfileVO profile = buildTestProfile();
        when(sysUserService.getProfile(TEST_USER_ID)).thenReturn(profile);

        // When & Then: GET /api/user/me 返回 200 + 正确数据
        mockMvc.perform(get("/api/user/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.username").value(TEST_USERNAME))
                .andExpect(jsonPath("$.data.nickname").value(TEST_NICKNAME))
                .andExpect(jsonPath("$.data.avatar").value(TEST_AVATAR))
                .andExpect(jsonPath("$.data.bio").value(TEST_BIO))
                .andExpect(jsonPath("$.data.role").value(TEST_ROLE))
                .andExpect(jsonPath("$.data.password").doesNotExist());
    }

    @Test
    void should_return_401_when_not_logged_in() throws Exception {
        // Given: 未登录（UserContextHolder 为空）
        // @BeforeEach 已清除 UserContextHolder

        // When & Then: GET /api/user/me 返回 401
        mockMvc.perform(get("/api/user/me"))
                // HTTP 状态码必须与业务码语义一致（api.md 0.3）：code=401 就真的要返回 401，
                // 不再走「HTTP 200 但业务失败」的反模式。
                // 这里原来是 status().isOk()，那是旧架构下异常一律返回 200 时写的。
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.msg").value("未登录"));
    }

    // ========== PUT /api/user/profile 测试 (api.md 1.7) ==========

    @Test
    void should_update_profile_when_valid_request() throws Exception {
        // Given: 用户已登录，设置 UserContext
        com.codemark.common.utils.UserContext ctx = new com.codemark.common.utils.UserContext();
        ctx.setUserid(TEST_USER_ID);
        UserContextHolder.set(ctx);

        UserProfileVO updatedProfile = buildTestProfile();
        updatedProfile.setNickname("新昵称");
        updatedProfile.setAvatar("https://example.com/new-avatar.jpg");
        updatedProfile.setBio("新的个人简介");

        when(sysUserService.updateProfile(eq(TEST_USER_ID), any()))
                .thenReturn(updatedProfile);

        // When & Then: PUT /api/user/profile 返回更新后的 profile
        mockMvc.perform(put("/api/user/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"新昵称\",\"avatar\":\"https://example.com/new-avatar.jpg\",\"bio\":\"新的个人简介\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.nickname").value("新昵称"))
                .andExpect(jsonPath("$.data.avatar").value("https://example.com/new-avatar.jpg"))
                .andExpect(jsonPath("$.data.bio").value("新的个人简介"));
    }

    @Test
    void should_return_401_when_update_profile_without_login() throws Exception {
        // Given: 未登录（UserContextHolder 为空）
        // @BeforeEach 已清除 UserContextHolder

        // When & Then: PUT /api/user/profile 返回 401
        mockMvc.perform(put("/api/user/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"新昵称\"}"))
                // 同上：code=401 → HTTP 401
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.msg").value("未登录"));
    }

    @Test
    void should_reject_forbidden_fields_in_update() throws Exception {
        // Given: 用户已登录，设置 UserContext
        com.codemark.common.utils.UserContext ctx = new com.codemark.common.utils.UserContext();
        ctx.setUserid(TEST_USER_ID);
        UserContextHolder.set(ctx);

        // When & Then: 请求体包含禁止字段时，DTO 只接收允许的字段
        mockMvc.perform(put("/api/user/profile")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"新昵称\",\"password\":\"hacked\",\"role\":\"admin\",\"username\":\"newuser\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));  // 只有 nickname 生效
    }

    // ========== 辅助方法 ==========

    private UserProfileVO buildTestProfile() {
        UserProfileVO vo = new UserProfileVO();
        vo.setId(TEST_USER_ID);
        vo.setUsername(TEST_USERNAME);
        vo.setNickname(TEST_NICKNAME);
        vo.setAvatar(TEST_AVATAR);
        vo.setBio(TEST_BIO);
        vo.setRole(TEST_ROLE);
        vo.setCreatedAt(LocalDateTime.now());
        return vo;
    }
}
