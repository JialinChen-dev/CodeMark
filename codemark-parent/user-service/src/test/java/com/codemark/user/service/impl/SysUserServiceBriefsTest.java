package com.codemark.user.service.impl;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.user.entity.SysUser;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 批量用户简要信息（/internal/users/briefs）的单元测试 —— 内容服务组装
 * author 字段的数据源（api.md 2.1 前瞻设计 + Day13 决策 5）。
 *
 * <p>契约要点：只回 id/nickname/avatar 三字段（投影不含密码等敏感列）；
 * 入参为空直接回空表，不打库；传入不存在的 id 不报错，调用方（内容服务）
 * 负责对缺失者降级占位。</p>
 */
@ExtendWith(MockitoExtension.class)
class SysUserServiceBriefsTest {

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private SysUserRoleMapper sysUserRoleMapper;

    @InjectMocks
    private SysUserServiceImpl service;

    @BeforeAll
    static void initMybatisPlusMeta() {
        MybatisPlusTestSupport.initTableInfo(SysUser.class);
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "baseMapper", sysUserMapper);
    }

    private SysUser user(long id, String nickname, String avatar) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setNickname(nickname);
        u.setAvatar(avatar);
        u.setPassword("不该出现在 VO 里的密文");
        return u;
    }

    @Test
    @DisplayName("批量返回 id/nickname/avatar 三字段")
    void returnsBriefsForExistingUsers() {
        when(sysUserMapper.selectList(any())).thenReturn(List.of(
                user(1001L, "阿七", "http://a/7.png"),
                user(1002L, "小八", null)));

        List<UserBriefVO> briefs = service.getBriefs(List.of(1001L, 1002L));

        assertThat(briefs).hasSize(2);
        assertThat(briefs.get(0).getId()).isEqualTo(1001L);
        assertThat(briefs.get(0).getNickname()).isEqualTo("阿七");
        assertThat(briefs.get(0).getAvatar()).isEqualTo("http://a/7.png");
        assertThat(briefs.get(1).getAvatar()).isNull();
    }

    @Test
    @DisplayName("入参为空 → 空表且不打库（IN () 卫语句）")
    void returnsEmptyWithoutQueryingForEmptyIds() {
        assertThat(service.getBriefs(List.of())).isEmpty();
        assertThat(service.getBriefs(null)).isEmpty();
        verifyNoInteractions(sysUserMapper);
    }
}
