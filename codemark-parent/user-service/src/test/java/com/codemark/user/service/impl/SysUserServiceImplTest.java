package com.codemark.user.service.impl;

import com.codemark.common.auth.JwtPayload;
import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.utils.JwtUtils;
import com.codemark.user.dto.LoginRequest;
import com.codemark.user.entity.SysUser;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.vo.LoginVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 登录签发 token + 角色快照（第二层查库的数据源）测试。
 *
 * <p>Seam：SysUserServiceImpl 的公开方法。
 * Mock 依赖：SysUserMapper / SysUserRoleMapper。JwtUtils 用真实例子（@Spy），
 * 因为要断言「签出来的 token 能被解析回正确的 userId」——mock 一个 JwtUtils 就等于没测。</p>
 */
@ExtendWith(MockitoExtension.class)
class SysUserServiceImplTest {

    private static final String SECRET = "codemark-day08-test-secret-key-0123456789";
    private static final Long USER_ID = 1001L;

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private SysUserRoleMapper sysUserRoleMapper;

    @Spy
    private JwtUtils jwtUtils = new JwtUtils(SECRET, 7200L);

    @InjectMocks
    private SysUserServiceImpl service;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        // ServiceImpl 的 baseMapper 由父类持有，Mockito 注入不稳定，这里显式塞
        ReflectionTestUtils.setField(service, "baseMapper", sysUserMapper);
    }

    @Test
    @DisplayName("登录成功签发真实 JWT，可解析回 userId 与角色")
    void login_should_issue_real_jwt() {
        SysUser user = buildUser(USER_ID, "alice", (byte) 1);
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(sysUserRoleMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of("user"));

        LoginVO vo = service.login(loginRequest("alice", "Secret123"));

        assertThat(vo.getToken()).isNotNull().isNotBlank();
        JwtPayload payload = jwtUtils.parse(vo.getToken());
        // 肯定性断言：token 里的就是这个人，不是「随便一个人」
        assertThat(payload.getUserId()).isEqualTo(USER_ID);
        assertThat(payload.getRoles()).containsExactly("user");
        assertThat(vo.getExpiresIn()).isEqualTo(7200);
    }

    @Test
    @DisplayName("管理员登录签发的 token 带 admin 角色")
    void login_should_carry_admin_role() {
        SysUser user = buildUser(USER_ID, "root", (byte) 1);
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(sysUserRoleMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of("user", "admin"));

        LoginVO vo = service.login(loginRequest("root", "Secret123"));

        assertThat(jwtUtils.parse(vo.getToken()).getRoles()).contains("admin");
    }

    @Test
    @DisplayName("密码错误拒绝登录")
    void login_should_reject_wrong_password() {
        when(sysUserMapper.selectOne(any())).thenReturn(buildUser(USER_ID, "alice", (byte) 1));

        assertThatThrownBy(() -> service.login(loginRequest("alice", "WrongPassword")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("用户名或密码错误");
    }

    @Test
    @DisplayName("禁用账号拒绝登录")
    void login_should_reject_disabled_account() {
        when(sysUserMapper.selectOne(any())).thenReturn(buildUser(USER_ID, "alice", (byte) 0));

        assertThatThrownBy(() -> service.login(loginRequest("alice", "Secret123")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("禁用");
    }

    @Test
    @DisplayName("角色快照反映数据库当前状态：被禁用的管理员 enabled=false")
    void role_snapshot_should_reflect_disabled_admin() {
        when(sysUserMapper.selectById(USER_ID)).thenReturn(buildUser(USER_ID, "root", (byte) 0));
        when(sysUserRoleMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of("admin"));

        RoleSnapshot snapshot = service.getRoleSnapshot(USER_ID);

        assertThat(snapshot.getUserId()).isEqualTo(USER_ID);
        assertThat(snapshot.getRoles()).containsExactly("admin");
        assertThat(snapshot.isEnabled()).isFalse();
    }

    @Test
    @DisplayName("角色快照：无任何角色记录时兜底为 user")
    void role_snapshot_should_fallback_to_user_role() {
        when(sysUserMapper.selectById(USER_ID)).thenReturn(buildUser(USER_ID, "alice", (byte) 1));
        when(sysUserRoleMapper.selectRoleCodesByUserId(USER_ID)).thenReturn(List.of());

        assertThat(service.getRoleSnapshot(USER_ID).getRoles()).containsExactly("user");
    }

    @Test
    @DisplayName("角色快照：用户不存在时 enabled=false，网关据此拒绝")
    void role_snapshot_should_mark_missing_user_disabled() {
        when(sysUserMapper.selectById(eq(9999L))).thenReturn(null);
        when(sysUserRoleMapper.selectRoleCodesByUserId(eq(9999L))).thenReturn(List.of());

        assertThat(service.getRoleSnapshot(9999L).isEnabled()).isFalse();
    }

    private SysUser buildUser(Long id, String username, byte status) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setPassword(encoder.encode("Secret123"));
        user.setNickname(username);
        user.setStatus(status);
        return user;
    }

    private LoginRequest loginRequest(String username, String password) {
        LoginRequest request = new LoginRequest();
        request.setUsername(username);
        request.setPassword(password);
        return request;
    }
}
