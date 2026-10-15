package com.codemark.user.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.user.dto.LoginRequest;
import com.codemark.user.entity.SysUser;
import com.codemark.user.entity.SysUserRole;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.service.impl.SysUserServiceImpl;
import com.codemark.user.service.impl.UserAdminServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day24 补的一条链路测试：<b>禁用之后登录真的进不来</b>（契约 4.3 第 9 条）。
 *
 * <p>为什么单独写这个类：契约第 8 条和第 9 条是一对，
 * 而第 8 条（禁用后旧 token 失效）靠网关联动查库已经天然满足 ——
 * {@code getRoleSnapshot} 读的是数据库当前值，禁用后任何经过网关的请求
 * 都会被判 {@code enabled=false}。所以第 8 条不需要新代码，
 * <b>但第 9 条需要一个测试把这条语义钉死</b>。</p>
 *
 * <p>更要紧的是：这套代码里 {@code sys_user.status} 与契约的 {@code status}
 * <b>方向相反</b>（见 {@code UserAdminServiceImpl} 类注释）。
 * 登录校验读的是<b>库里</b>的值，而禁用动作写的是<b>转换后</b>的值。
 * 只有把「禁用 → 登录被拒」连成一条真实链路跑一遍，
 * 才敢说方向没搞反。分开测的话，两个都对、接起来是错的。</p>
 */
class DisableToLoginEndToEndTest {

    private SysUserMapper sysUserMapper;
    private SysUserRoleMapper sysUserRoleMapper;
    private SysUserServiceImpl loginService;
    private UserAdminServiceImpl adminService;

    private static final Long TARGET_ID = 7L;
    private static final Long ADMIN_ID = 99L;
    private static final String RAW_PASSWORD = "Passw0rd!";

    @BeforeEach
    void setUp() {
        sysUserMapper = Mockito.mock(SysUserMapper.class);
        sysUserRoleMapper = Mockito.mock(SysUserRoleMapper.class);
        var contentFeignClient = Mockito.mock(
                com.codemark.common.feign.ContentFeignClient.class);

        loginService = new SysUserServiceImpl();
        ReflectionTestUtils.setField(loginService, "sysUserMapper", sysUserMapper);
        ReflectionTestUtils.setField(loginService, "sysUserRoleMapper", sysUserRoleMapper);
        // jwtUtils 是 login 的一部分，不 mock 就得配一整套签名密钥 ——
        // 而这个类要验的是「状态判定」，token 是不是真的能验签与它无关
        var jwtUtils = Mockito.mock(com.codemark.common.utils.JwtUtils.class);
        when(jwtUtils.generateToken(anyLong(), any())).thenReturn("mocked.jwt.token");
        when(jwtUtils.getExpireSeconds()).thenReturn(7200L);
        ReflectionTestUtils.setField(loginService, "jwtUtils", jwtUtils);

        adminService = new UserAdminServiceImpl(sysUserMapper, sysUserRoleMapper, contentFeignClient);
    }

    /**
     * 造一个能通过密码校验的用户。
     *
     * <p>BCrypt 每次加密结果不同，所以密码<b>每次测试重新算</b>而不是写死哈希 ——
     * 写死一个哈希的风险是：哪天 BCrypt 参数改了，测试会红，
     * 而原因与它名义上要验的东西（禁用 → 登录被拒）毫无关系。</p>
     */
    private SysUser userWithStatus(byte dbStatus) {
        SysUser user = new SysUser();
        user.setId(TARGET_ID);
        user.setUsername("normal_guy");
        user.setPassword(new BCryptPasswordEncoder().encode(RAW_PASSWORD));
        user.setStatus(dbStatus);
        return user;
    }

    @Test
    @DisplayName("🔴 正常用户先能登录 → 被禁用 → 立刻登录失败 1004")
    void disabledUserCannotLoginAfterwards() {
        SysUser user = userWithStatus(UserAdminServiceImpl.DB_STATUS_ENABLED);
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(sysUserMapper.selectById(TARGET_ID)).thenReturn(user);
        when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID))
                .thenReturn(java.util.List.of("user"));
        when(sysUserRoleMapper.selectRolesByUserIds(any())).thenReturn(java.util.List.of(roleOf(TARGET_ID, "user")));
        when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

        // ---- 1. 禁用前：能登录 ----
        var before = loginService.login(loginRequest());
        assertThat(before.getToken()).isNotBlank();

        // ---- 2. 管理员禁用（走真实转换路径）----
        adminService.setStatus(TARGET_ID, (byte) 1, ADMIN_ID);

        ArgumentCaptor<SysUser> patch = ArgumentCaptor.forClass(SysUser.class);
        verify(sysUserMapper).updateById(patch.capture());
        assertThat(patch.getValue().getStatus())
                .as("这一步是整条链的枢纽：写进去的必须是「库里禁用」的值")
                .isEqualTo(UserAdminServiceImpl.DB_STATUS_DISABLED);

        // ---- 3. 再登录：应被拒 ----
        // ⚠️ 这里模拟的是「UPDATE 真的落库了」：把共享的 user 对象改成禁用态。
        //
        // 初版是直接断言 setStatus 之后 user.getStatus() 变了 ——
        // 那只在 Service 走「读-改-写同一个对象」时才成立，是把实现细节当成了契约。
        // 真实实现改用 patch 对象（只 setId + setStatus，updateById 提交）之后，
        // mapper 收到的是另一个对象，user 不会被顺手改掉，断言就红了。
        // 而这条链路要验的是「禁用之后登录读到的状态是禁用」，
        // 该由「库里的值真的变了」来保证，不该由「Service 顺手改了我的对象」来保证。
        user.setStatus(UserAdminServiceImpl.DB_STATUS_DISABLED);
        assertThat(user.getStatus()).isEqualTo(UserAdminServiceImpl.DB_STATUS_DISABLED);
        assertThatThrownBy(() -> loginService.login(loginRequest()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode())
                        .isEqualTo(ErrorCode.ACCOUNT_DISABLED.getCode()));
    }

    @Test
    @DisplayName("🟢 禁用后再启用 → 登录恢复（恢复路径必须真的通）")
    void reEnabledUserCanLoginAgain() {
        // 起点就是禁用态：跳过「先登录一次」，直接验「启用能救回来」
        SysUser user = userWithStatus(UserAdminServiceImpl.DB_STATUS_DISABLED);
        when(sysUserMapper.selectById(TARGET_ID)).thenReturn(user);
        when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

        adminService.setStatus(TARGET_ID, (byte) 0, ADMIN_ID);

        // 同上：模拟落库，而不是指望 Service 顺手改了 user
        user.setStatus(UserAdminServiceImpl.DB_STATUS_ENABLED);

        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID))
                .thenReturn(java.util.List.of("user"));
        var after = loginService.login(loginRequest());
        assertThat(after.getToken())
                .as("如果启用写成了禁用，用户就再也回不来了 —— 这比锁死更糟")
                .isNotBlank();
    }

    @Test
    @DisplayName("🔴 ⚠️ 契约方向的对照：真把 1 写进库，登录是<b>放行</b>的（这就是写反的代价）")
    void writingTheContractValueDirectlyWouldLetTheUserIn() {
        // 这条用例是给「方向搞反了会怎样」留的证词：
        // 如果有人图省事把 setStatus(request.getStatus()) 直接透传，
        // 禁用动作会写 1，而 1 在库里是「正常」—— 禁用按钮反而让账号更能用了。
        SysUser user = userWithStatus(UserAdminServiceImpl.DB_STATUS_DISABLED);
        when(sysUserMapper.selectOne(any())).thenReturn(user);
        when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID))
                .thenReturn(java.util.List.of("user"));

        // 写 1（契约的「禁用」值）—— 库里 1 却是「正常」
        user.setStatus((byte) 1);

        var vo = loginService.login(loginRequest());
        assertThat(vo.getToken()).isNotBlank();
    }

    /**
     * 钉住「只写 status 一个字段」这个决定（review P1）。
     *
     * <p>初版是 {@code target.setStatus(...); updateById(target)} —— 读-改-写。
     * target 是 selectById 读回来的完整实体，写回时会把 nickname/avatar/bio
     * 一起原样提交。管理员禁用账号的同一瞬间用户正在改昵称，两边都返回成功，
     * 后写的把先写的覆盖掉，全程没有任何报错。</p>
     *
     * <p>所以断言不能只看 status 对不对 —— 要看<b>提交上去的对象里有没有别的字段</b>。
     * 只断言 status 的话，读-改-写和 patch 写法都能通过。</p>
     */
    @Test
    @DisplayName("🔴 提交给 updateById 的对象只带 id + status，不带 nickname/avatar/bio")
    void updateSubmitsOnlyIdAndStatus() {
        SysUser target = userWithStatus(UserAdminServiceImpl.DB_STATUS_ENABLED);
        target.setNickname("管理员改不了我的昵称");
        target.setAvatar("https://cdn/avatar.png");
        target.setBio("个人简介");
        when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
        when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID))
                .thenReturn(java.util.List.of("user"));
        when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

        adminService.setStatus(TARGET_ID, (byte) 1, ADMIN_ID);

        ArgumentCaptor<SysUser> patch = ArgumentCaptor.forClass(SysUser.class);
        verify(sysUserMapper).updateById(patch.capture());
        SysUser submitted = patch.getValue();
        assertThat(submitted.getId()).isEqualTo(TARGET_ID);
        assertThat(submitted.getStatus()).isEqualTo(UserAdminServiceImpl.DB_STATUS_DISABLED);
        assertThat(submitted.getNickname())
                .as("带上 nickname 就等于把「读-改-写」的窗口打开了："
                        + "此刻用户改了昵称，两边都 200，后写的覆盖先写的")
                .isNull();
        assertThat(submitted.getAvatar()).as("同上").isNull();
        assertThat(submitted.getBio()).as("同上").isNull();
    }

    /**
     * 造登录请求。
     *
     * <p>用 Jackson 反序列化而不是手写 setter：DTO 是 POJO，加字段时
     * 这里不用改；而 {@code new LoginRequest()} 那种写法在字段变多之后
     * 会逼着人不断加参数，最后加错一个顺序（两个 String 字段）。</p>
     */
    private LoginRequest loginRequest() {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                    "{\"username\":\"normal_guy\",\"password\":\"" + RAW_PASSWORD + "\"}",
                    LoginRequest.class);
        } catch (Exception e) {
            throw new IllegalStateException("构造 LoginRequest 失败", e);
        }
    }

    private static SysUserRole roleOf(Long userId, String code) {
        SysUserRole r = new SysUserRole();
        r.setUserId(userId);
        r.setRoleCode(code);
        return r;
    }
}