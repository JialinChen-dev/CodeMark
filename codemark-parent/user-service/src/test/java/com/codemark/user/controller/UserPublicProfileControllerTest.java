package com.codemark.user.controller;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.Result;
import com.codemark.user.service.SysUserService;
import com.codemark.user.vo.UserPublicVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 1.6「查看用户公开信息」的控制器测试。
 *
 * <p>Seam：HTTP 接口 {@code GET /api/user/users/{userId}}。
 * Mock：{@link SysUserService}（本库资料）+ {@link ContentFeignClient}（跨服务统计）。</p>
 *
 * <p>最有价值的一条是「不含敏感字段」。契约原文：响应对象请<b>显式构造</b>，
 * 不要"先展开内部对象再删敏感字段" —— 后者在将来给实体加字段时会静默泄露，
 * 因为加字段的人不会想起这里还要删。这条测试就是那个"加字段的人"的警报器。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class UserPublicProfileControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SysUserService sysUserService;

    @MockBean
    private ContentFeignClient contentFeignClient;

    private static final Long USER_ID = 1001L;

    @BeforeEach
    void stubUser() {
        UserPublicVO profile = new UserPublicVO();
        profile.setId(USER_ID);
        profile.setNickname("阿七");
        profile.setAvatar("http://a/7.png");
        profile.setBio("后端一枚");
        profile.setContentCount(2);
        profile.setLikeCount(5);
        when(sysUserService.getPublicProfile(anyLong())).thenReturn(profile);
    }

    @Test
    @DisplayName("返回 6 个契约字段，统计来自 content-service")
    void returnsContractFields() throws Exception {
        ContentStatsVO stats = new ContentStatsVO();
        stats.setUserId(USER_ID);
        stats.setContentCount(2);
        stats.setLikeCount(5);
        when(contentFeignClient.getStats(anyList())).thenReturn(Result.success(List.of(stats)));

        mockMvc.perform(get("/api/user/users/" + USER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(USER_ID))
                .andExpect(jsonPath("$.data.nickname").value("阿七"))
                .andExpect(jsonPath("$.data.avatar").value("http://a/7.png"))
                .andExpect(jsonPath("$.data.bio").value("后端一枚"))
                .andExpect(jsonPath("$.data.contentCount").value(2))
                .andExpect(jsonPath("$.data.likeCount").value(5));
    }

    @Test
    @DisplayName("公开接口不含 username / role / createdAt（加字段的人靠这条测试报警）")
    void hidesPrivateFields() throws Exception {
        when(contentFeignClient.getStats(anyList())).thenReturn(Result.success(List.of()));

        mockMvc.perform(get("/api/user/users/" + USER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").doesNotExist())
                .andExpect(jsonPath("$.data.role").doesNotExist())
                .andExpect(jsonPath("$.data.createdAt").doesNotExist())
                .andExpect(jsonPath("$.data.phone").doesNotExist())
                .andExpect(jsonPath("$.data.status").doesNotExist());
    }

    /**
     * 非数字 userId → 400，不是 500。
     *
     * <p>表面在测 1.6，实际钉的是 common 里那个共享的 {@code GlobalExceptionHandler}：
     * 参数类型转换失败抛 {@code MethodArgumentTypeMismatchException}，如果没人认领它，
     * 就会掉进兜底的 {@code Exception} handler 变成 500 —— 客户端的错被记成系统的错。
     * 项目约定「参数层错误一律 400，不新造业务码」，500 会让监控把用户手滑当成线上故障。
     * （联调时发现：{@code /api/user/users/abc} 与超出 Long 范围的 id 当时都返回 500。）</p>
     */
    @Test
    @DisplayName("非数字 id → 400 参数错误（不是 500 系统异常）")
    void returnsBadRequestForNonNumericId() throws Exception {
        mockMvc.perform(get("/api/user/users/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    // 注：「统计补 0」和「content-service 挂了降级」不在这里测 ——
    // 那些逻辑在 SysUserServiceImpl.applyPublishedStats 里，而本类的 SysUserService 是 mock，
    // 在这里断言等于断言 mock 返回什么。它们由 SysUserServicePublicProfileTest 覆盖。

    @Test
    @DisplayName("用户不存在 → 404 / 1001，且不惊动 content-service")
    void returnsNotFoundAndSkipsStats() throws Exception {
        when(sysUserService.getPublicProfile(anyLong()))
                .thenThrow(new com.codemark.common.exception.BusinessException(
                        com.codemark.common.exception.ErrorCode.USER_NOT_FOUND));

        mockMvc.perform(get("/api/user/users/9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(1001));

        verify(contentFeignClient, never()).getStats(anyList());
    }
}
