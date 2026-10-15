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

    /**
     * 🔴 Day26真实故障：库里4 个早期注册的账号（test / test2 / day10chk90177 / test4）
     * 的 nickname 是 <b>NULL</b>。它们发过评论，于是
     * 「作者昵称」一路带着null 传到前端 content-service 的 author 字段、
     * interaction-service 的评论 user 字段 —— 前端 {@code CommentItem}拿它取首字母，
     * {@code null.slice(...)} 直接抛错，**整棵评论树渲染中断**：
     * 页面爆红，且此后返回首页、点发送、点展开全部失效（渲染循环已崩）。
     *
     * <p>契约 api.md 2.1 的 {@code AuthorBrief.nickname} 写的是 {@code string}
     * ——非空。出参给 null 就是<b>违反契约</b>，而前端任何一处
     * {@code nickname.something()} 都会成为爆红点。</p>
     */
    @Test
    @DisplayName("🔴 nickname 为 NULL 时必须给占位值，不能原样透传（契约要求 string 非空）")
    void substitutesPlaceholderWhenNicknameIsNull() {
        when(sysUserMapper.selectList(any())).thenReturn(List.of(
                user(2001L, null, null),
                user(2002L, "正常昵称", null)));

        List<UserBriefVO> briefs = service.getBriefs(List.of(2001L, 2002L));

        // ⚠️ 不能写成 assertThat(x).as("…").isNotNull() ——
        // AssertJ 的 as() 换了描述符后泛型推不出来（编译报「找不到 assertThat(String,String)」）。
        // 要带说明就先把值取出来，用 assertThat(value, "说明") 的双参重载。
        String nullNickname = briefs.get(0).getNickname();
        assertThat(nullNickname)
                .as("null 昵称原样透传会让前端 nickname.slice() 抛错，页面整个崩掉")
                .isNotNull()
                .isNotBlank();
        assertThat(briefs.get(1).getNickname()).isEqualTo("正常昵称");
    }

    @Test
    @DisplayName("🔴 nickname 为空串也当缺省处理（不是只有 null 才兜）")
    void substitutesPlaceholderWhenNicknameIsBlank() {
        when(sysUserMapper.selectList(any())).thenReturn(List.of(user(2003L, "   ", null)));

        List<UserBriefVO> briefs = service.getBriefs(List.of(2003L));

        assertThat(briefs.get(0).getNickname()).isNotBlank();
    }
}
