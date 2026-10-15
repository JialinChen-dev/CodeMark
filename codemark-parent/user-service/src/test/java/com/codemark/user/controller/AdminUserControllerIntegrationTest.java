package com.codemark.user.controller;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.user.service.SysUserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 后台用户接口的第二道门（契约 4.3 / 4.4 + 前端已按此联调）。
 *
 * <p><b>本类只测一件事：非管理员进不来。</b>
 * 数据、约束、分页语义都在 {@code UserAdminServiceImplTest} 里测过了；
 * 这里测的是「请求能不能走到 Service」—— 那是另一层的东西，
 * 单测永远测不到，因为它直接 new对象、绕过了所有拦截器。</p>
 *
 * <h3>为什么必须有第二道门（契约 4.3 第 1 条）</h3>
 * <p>第一道门在网关，按 {@code /api/admin/**} 判定。第二道门在服务内，
 * 防的是<b>「哪天路由前缀配错了」这个概率事件</b> ——
 * 比如网关那条规则少写了个字，或者有人临时给服务加了个直连入口。</p>
 *
 * <p>少写第二道门的后果：任何登录用户都能审核内容、禁用账号。
 * 而这类漏洞<b>不会被任何已有测试发现</b>：网关测试只测网关，
 * 服务集成测试用 MockMvc 打服务<b>根本不经过网关</b>。
 * 两边都绿，中间那道缝一直敞着。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminUserControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    /**
     * 用 MockBean 而不是 H2：本类只关心「能不能进到 Service」，
     * 数据层的正确性由 Service 单测负责。
     *
     * <p>⚠️ 这里正是记忆里那条「{@code @MockBean} 掩盖所有装配期问题」的适用场景：
     * 用它换来的简洁是真实的，代价是<b>别指望这个类能发现装配错误</b>。</p>
     */
    @MockBean
    private SysUserService sysUserService;

    @MockBean
    private com.codemark.user.service.UserAdminService userAdminService;

    // ============================================================
    @Test
    @DisplayName("🔴 4.4 未登录（无 X-User-Id）→ 401，且 Service 一个方法都没被调")
    void rejectsAnonymousStatusChange() throws Exception {
        mockMvc.perform(put("/api/admin/users/7/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));

        verify(userAdminService, never()).setStatus(anyLong(), any(), anyLong());
    }

    @Test
    @DisplayName("🔴 4.4 已登录但角色是 user → 403，且 Service 没被调")
    void rejectsNonAdminStatusChange() throws Exception {
        mockMvc.perform(put("/api/admin/users/7/status")
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "user")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isForbidden())
                // 业务码 4003 与 HTTP 403 是两个数：这里容易写成 403 然后看着 403 却仍失败
                .andExpect(jsonPath("$.code").value(4003));

        verify(userAdminService, never()).setStatus(anyLong(), any(), anyLong());
    }

    @Test
    @DisplayName("🔴 4.3 未登录 → 401")
    void rejectsAnonymousUserList() throws Exception {
        mockMvc.perform(get("/api/admin/users"))
                .andExpect(status().isUnauthorized());
        verify(userAdminService, never()).page(any());
    }

    @Test
    @DisplayName("🔴 4.3 已登录但非管理员 → 403")
    void rejectsNonAdminUserList() throws Exception {
        mockMvc.perform(get("/api/admin/users")
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "user")
                        .header("X-Roles-Verified", "true"))
                .andExpect(status().isForbidden());
        verify(userAdminService, never()).page(any());
    }

    // ============================================================
    @Test
    @DisplayName("🟢 4.4 管理员 → 200，operatorId 取自可信头（不是请求体）")
    void allowsAdminStatusChange() throws Exception {
        org.mockito.Mockito.when(userAdminService.setStatus(eq(7L), eq((byte) 1), eq(99L)))
                .thenReturn(new com.codemark.user.dto.AdminUserStatusDTO(7L, 1));

        mockMvc.perform(put("/api/admin/users/7/status")
                        .header("X-User-Id", "99")
                        .header("X-User-Roles", "user,admin")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(7))
                .andExpect(jsonPath("$.data.status").value(1));
    }

    @Test
    @DisplayName("🔴 伪造 operatorId 在请求体里 → 无效（契约里根本没有这个字段）")
    void operatorIdCannotBeForged() throws Exception {
        org.mockito.Mockito.when(userAdminService.setStatus(eq(7L), eq((byte) 1), eq(99L)))
                .thenReturn(new com.codemark.user.dto.AdminUserStatusDTO(7L, 1));

        mockMvc.perform(put("/api/admin/users/7/status")
                        .header("X-User-Id", "99")
                        .header("X-User-Roles", "admin")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1,\"operatorId\":1}"))
                .andExpect(status().isOk());

        // operatorId 必须是 99（头里的），请求体里那个 1 被 DTO 直接忽略
        verify(userAdminService).setStatus(7L, (byte) 1, 99L);
    }

    @Test
    @DisplayName("🔴 4.4 管理员禁自己 → 403 FORBIDDEN 透传到 HTTP 层")
    void propagatesDisableSelfAsForbidden() throws Exception {
        org.mockito.Mockito.when(userAdminService.setStatus(eq(99L), eq((byte) 1), eq(99L)))
                .thenThrow(new BusinessException(ErrorCode.FORBIDDEN, "不能禁用自己"));

        mockMvc.perform(put("/api/admin/users/99/status")
                        .header("X-User-Id", "99")
                        .header("X-User-Roles", "admin")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(4003))
                .andExpect(jsonPath("$.msg").value("不能禁用自己"));
    }

    @Test
    @DisplayName("🟢 4.3 管理员 → 200，status 不传就是全部（不是默认禁用）")
    void allowsAdminUserList() throws Exception {
        org.mockito.Mockito.when(userAdminService.page(any()))
                .thenReturn(com.codemark.common.result.PageVO.of(java.util.List.of(), 0L, 1L, 10L));

        mockMvc.perform(get("/api/admin/users")
                        .header("X-User-Id", "99")
                        .header("X-User-Roles", "admin")
                        .header("X-Roles-Verified", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(0));
    }
}