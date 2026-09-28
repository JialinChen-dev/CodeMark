package com.codemark.user.controller;

import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.user.service.SysUserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内部角色查询接口测试 —— 网关第二层查库的被调方。
 *
 * <p>Seam：GET /internal/users/{userId}/roles（只被网关通过服务发现调用，不经过网关路由）。
 * Mock 依赖：SysUserService。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class InternalUserControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private SysUserService sysUserService;

    @Test
    @DisplayName("返回用户当前角色与启用状态")
    void should_return_role_snapshot() throws Exception {
        RoleSnapshot snapshot = new RoleSnapshot();
        snapshot.setUserId(1001L);
        snapshot.setRoles(List.of("user", "admin"));
        snapshot.setEnabled(true);
        when(sysUserService.getRoleSnapshot(1001L)).thenReturn(snapshot);

        mockMvc.perform(get("/internal/users/1001/roles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value("1001"))
                .andExpect(jsonPath("$.data.roles[0]").value("user"))
                .andExpect(jsonPath("$.data.roles[1]").value("admin"))
                .andExpect(jsonPath("$.data.enabled").value(true));
    }

    @Test
    @DisplayName("用户被禁用时 enabled=false，网关据此拦截")
    void should_return_disabled_flag() throws Exception {
        RoleSnapshot snapshot = new RoleSnapshot();
        snapshot.setUserId(1002L);
        snapshot.setRoles(List.of("admin"));
        snapshot.setEnabled(false);
        when(sysUserService.getRoleSnapshot(1002L)).thenReturn(snapshot);

        mockMvc.perform(get("/internal/users/1002/roles"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.enabled").value(false));
    }

    @Test
    @DisplayName("批量用户简要信息：内容服务组装 author 的数据源（契约 2.1）")
    void should_return_user_briefs() throws Exception {
        UserBriefVO brief = new UserBriefVO();
        brief.setId(7L);
        brief.setNickname("阿七");
        brief.setAvatar("http://a/7.png");
        when(sysUserService.getBriefs(List.of(7L, 8L))).thenReturn(List.of(brief));

        mockMvc.perform(get("/internal/users/briefs?ids=7,8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].id").value("7"))
                .andExpect(jsonPath("$.data[0].nickname").value("阿七"))
                .andExpect(jsonPath("$.data[0].avatar").value("http://a/7.png"));
    }
}
