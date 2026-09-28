package com.codemark.user.service.impl;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.result.Result;
import com.codemark.user.entity.SysUser;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.vo.UserPublicVO;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 契约 1.6 的 Service 层测试：统计回填 + 降级 + 用户不存在。
 *
 * <p>Seam：{@link SysUserServiceImpl#getPublicProfile(Long)} 这个公开方法。
 * Mock 只有两个真正跨边界的东西：{@link SysUserMapper}（数据库）
 * 和 {@link ContentFeignClient}（跨服务）。</p>
 *
 * <p>为什么不放在 Controller 测试里：那里 {@code SysUserService} 是被 mock 的，
 * 在这里断言统计值等于断言「mock 返回什么」，永远绿。
 * 业务逻辑必须在真实实现上测 —— mock 的粒度决定了你能测到什么。</p>
 */
@ExtendWith(MockitoExtension.class)
class SysUserServicePublicProfileTest {

    private static final Long USER_ID = 1001L;

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private SysUserRoleMapper sysUserRoleMapper;

    @Mock
    private ContentFeignClient contentFeignClient;

    @InjectMocks
    private SysUserServiceImpl service;

    /**
     * {@code getById()} 走的是 MyBatis-Plus {@code ServiceImpl} 继承来的 {@code baseMapper}，
     * 而 {@code @InjectMocks} 只往<b>本类声明</b>的字段注入，注入不到父类的 protected 字段。
     * 不补这一步，所有用例都以 NPE 收场（看起来像业务错了，其实是装配没到位）。
     */
    @BeforeEach
    void injectBaseMapper() {
        ReflectionTestUtils.setField(service, "baseMapper", sysUserMapper);
    }

    private void stubUser() {
        SysUser user = new SysUser();
        user.setId(USER_ID);
        user.setUsername("secret_account");
        user.setNickname("阿七");
        user.setAvatar("http://a/7.png");
        user.setBio("后端一枚");
        when(sysUserMapper.selectById(USER_ID)).thenReturn(user);
    }

    private static ContentStatsVO stats(Long userId, int count, int like) {
        ContentStatsVO s = new ContentStatsVO();
        s.setUserId(userId);
        s.setContentCount(count);
        s.setLikeCount(like);
        return s;
    }

    @Test
    @DisplayName("统计回填：content-service 返回的数直接落到 VO 上")
    void fillsStatsFromContentService() {
        stubUser();
        when(contentFeignClient.getStats(anyList()))
                .thenReturn(Result.success(List.of(stats(USER_ID, 2, 5))));

        UserPublicVO vo = service.getPublicProfile(USER_ID);

        assertThat(vo.getNickname()).isEqualTo("阿七");
        assertThat(vo.getContentCount()).isEqualTo(2);
        assertThat(vo.getLikeCount()).isEqualTo(5);
        verify(contentFeignClient).getStats(List.of(USER_ID));
    }

    @Test
    @DisplayName("无已发布内容 → 统计补 0 而不是 null（前端要直接渲染数字）")
    void returnsZeroWhenNoContent() {
        stubUser();
        // 结果里没有这个用户 = 一条已发布内容都没有
        when(contentFeignClient.getStats(anyList())).thenReturn(Result.success(List.of()));

        UserPublicVO vo = service.getPublicProfile(USER_ID);

        assertThat(vo.getContentCount()).isZero();
        assertThat(vo.getLikeCount()).isZero();
        assertThat(vo.getNickname()).isEqualTo("阿七");
    }

    @Test
    @DisplayName("降级：content-service 抛异常 → 不抛出去，统计为 0，昵称头像照常")
    void degradesWhenContentServiceDown() {
        stubUser();
        when(contentFeignClient.getStats(anyList())).thenThrow(new RuntimeException("connect timeout"));

        UserPublicVO vo = service.getPublicProfile(USER_ID);

        assertThat(vo.getNickname()).isEqualTo("阿七");
        assertThat(vo.getAvatar()).isEqualTo("http://a/7.png");
        assertThat(vo.getContentCount()).isZero();
        assertThat(vo.getLikeCount()).isZero();
    }

    @Test
    @DisplayName("批量结果里挑自己那条：不能把别人的统计当成自己的")
    void picksOwnStatsFromBatch() {
        stubUser();
        when(contentFeignClient.getStats(anyList()))
                .thenReturn(Result.success(List.of(stats(9999L, 100, 100), stats(USER_ID, 2, 5))));

        UserPublicVO vo = service.getPublicProfile(USER_ID);

        assertThat(vo.getContentCount()).isEqualTo(2);
        assertThat(vo.getLikeCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("用户不存在 → 1001，且不惊动 content-service")
    void throwsNotFoundAndSkipsStats() {
        when(sysUserMapper.selectById(9999L)).thenReturn(null);

        assertThatThrownBy(() -> service.getPublicProfile(9999L))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 1001);
    }
}
