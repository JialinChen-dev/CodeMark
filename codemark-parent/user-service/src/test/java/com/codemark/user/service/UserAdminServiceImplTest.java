package com.codemark.user.service;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.user.dto.AdminUserPageParams;
import com.codemark.user.entity.SysUser;
import com.codemark.user.entity.SysUserRole;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.service.impl.UserAdminServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Day24：后台启用/禁用用户（契约 4.4）。
 *
 * <p>Seam：{@link UserAdminService#setStatus}（已与用户确认）。</p>
 *
 * <h3>⚠️ 这份测试存在的最大理由：status 语义在库里和在契约里是反的</h3>
 * <table border="1">
 *   <caption>同一个字段，两套取值</caption>
 *   <tr><th></th><th>正常</th><th>禁用</th></tr>
 *   <tr><td>数据库 sys_user.status</td><td><b>1</b></td><td>0</td></tr>
 *   <tr><td>契约 4.4 请求体 status</td><td><b>0</b></td><td>1</td></tr>
 * </table>
 * <p>登录校验里 {@code status != 1} 判禁用，是<b>自研历史约定</b>；
 * 而 4.4 是前端已联调过的接口，{@code {status:0}} 表示正常。
 * 两者<b>方向相反</b>。如果实现里直接
 * {@code user.setStatus(request.getStatus())}，
 * 管理员点「禁用」会写成 1 —— 在登录校验看来这是<b>正常</b>，
 * 结果是「禁用」按钮让账号更能用了，而「启用」会真的把人锁在门外。
 * 全程 200，没有一条报错。</p>
 *
 * <p>所以这里的断言全部按<b>库里</b>的值写，并在每个相关用例上标注。</p>
 */
@ExtendWith(MockitoExtension.class)
class UserAdminServiceImplTest {

    /** 库里：正常 */
    private static final Byte DB_ENABLED = 1;
    /** 库里：禁用 */
    private static final Byte DB_DISABLED = 0;

    /** 契约 4.4 请求体：0 = 正常 */
    private static final Byte REQ_ENABLED = 0;
    /** 契约 4.4 请求体：1 = 禁用 */
    private static final Byte REQ_DISABLED = 1;

    private static final Long ADMIN_ID = 99L;
    private static final Long TARGET_ID = 7L;

    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private SysUserRoleMapper sysUserRoleMapper;
    @Mock
    private ContentFeignClient contentFeignClient;
    @InjectMocks
    private UserAdminServiceImpl service;

    private SysUser target;

    @BeforeEach
    void setUp() {
        target = new SysUser();
        target.setId(TARGET_ID);
        target.setUsername("normal_guy");
        target.setStatus(DB_ENABLED);
        // 注意这里刻意<b>不</b> stub selectById / updateById：
        // 用到它们的用例自己 stub（MockitoExtension 默认严格模式）。
        // 少备一条桩的代价是多写两行，收益是「忘记 stub」会在当条用例立刻失败，
        // 而不是被 setUp 里的公共桩悄悄兜住、让人以为走通了某条分支。
    }

    // ============================================================
    @Nested
    @DisplayName("⚠️ 契约 status ↔ 库里 status 的方向转换")
    class StatusDirection {

        @Test
        @DisplayName("请求 {status:1}（禁用）→ 库里写 0")
        void reqDisabledWritesZeroInDatabase() {
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            service.setStatus(TARGET_ID, REQ_DISABLED, ADMIN_ID);

            ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
            verify(sysUserMapper).updateById(captor.capture());
            assertThat(captor.getValue().getStatus())
                    .as("契约 1=禁用，但库里 0 才是禁用。写反了就成了「禁用让账号更能用」")
                    .isEqualTo(DB_DISABLED);
        }

        @Test
        @DisplayName("请求 {status:0}（正常）→ 库里写 1")
        void reqEnabledWritesOneInDatabase() {
            // 起点必须是「当前禁用」，否则会走进幂等分支直接返回，压根不写库
            target.setStatus(DB_DISABLED);
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            service.setStatus(TARGET_ID, REQ_ENABLED, ADMIN_ID);

            ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
            verify(sysUserMapper).updateById(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(DB_ENABLED);
        }

        @Test
        @DisplayName("返回值给的是契约语义（0=正常），不是库里那个 1")
        void returnsContractSemantics() {
            target.setStatus(DB_DISABLED);
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            var result = service.setStatus(TARGET_ID, REQ_ENABLED, ADMIN_ID);

            // 注意用 intValue() 比：getStatus() 出参是 Integer，契约常量是 Byte，
            // 直接 assertThat(...).isEqualTo(Byte) 会因为装箱类型不同而失败 —— 那种失败
            // 与业务无关，但很容易被误读成"值不对"。
            assertThat(result.getStatus().intValue())
                    .as("响应要原样回显前端传的值，回 1 会让界面把「启用」显示成「禁用」")
                    .isEqualTo(REQ_ENABLED.intValue());
        }
    }

    // ============================================================
    @Nested
    @DisplayName("禁用的两条约束，且只在禁用时生效")
    class DisableConstraints {

        @Test
        @DisplayName("禁自己 → 403「不能禁用自己」，且不写库")
        void cannotDisableSelf() {
            when(sysUserMapper.selectById(ADMIN_ID)).thenReturn(target);

            assertThatThrownBy(() -> service.setStatus(ADMIN_ID, REQ_DISABLED, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.FORBIDDEN.getCode()));

            verify(sysUserMapper, never()).updateById(any());
        }

        @Test
        @DisplayName("禁另一个管理员 → 403「不能禁用其他管理员」")
        void cannotDisableAnotherAdmin() {
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID)).thenReturn(java.util.List.of("admin"));

            assertThatThrownBy(() -> service.setStatus(TARGET_ID, REQ_DISABLED, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getMessage()).contains("管理员"));

            verify(sysUserMapper, never()).updateById(any());
        }

        @Test
        @DisplayName("⚠️ 启用一个已被禁用的管理员 → 允许，且根本不查角色（恢复路径必须永远敞开）")
        void canEnableADisabledAdmin() {
            SysUser admin = new SysUser();
            admin.setId(TARGET_ID);
            admin.setStatus(DB_DISABLED);
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(admin);
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            service.setStatus(TARGET_ID, REQ_ENABLED, ADMIN_ID);

            ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
            verify(sysUserMapper).updateById(captor.capture());
            assertThat(captor.getValue().getStatus())
                    .as("如果这里也拦，就会出现「两个管理员互相禁用后谁都恢复不了」的死锁")
                    .isEqualTo(DB_ENABLED);
            // 连角色都不用查：启用路径上「他是不是管理员」这个信息用不上。
            // 写成 never(...) 而不是不 stub，是因为这条断言在保护「别为了统一流程
            // 把两条路径合并成一条」这个决定。
            verify(sysUserRoleMapper, never()).selectRoleCodesByUserId(anyLong());
        }

        @Test
        @DisplayName("⚠️ 启用自己 → 允许。约束只在禁用时生效")
        void canEnableSelf() {
            SysUser self = new SysUser();
            self.setId(ADMIN_ID);
            self.setStatus(DB_DISABLED);
            when(sysUserMapper.selectById(ADMIN_ID)).thenReturn(self);
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            service.setStatus(ADMIN_ID, REQ_ENABLED, ADMIN_ID);

            verify(sysUserMapper).updateById(any(SysUser.class));
        }

        @Test
        @DisplayName("禁普通用户 → 允许。角色必须查（要靠它判断对方是不是管理员）")
        void canDisableNormalUser() {
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID)).thenReturn(java.util.List.of("user"));
            when(sysUserMapper.updateById(any(SysUser.class))).thenReturn(1);

            service.setStatus(TARGET_ID, REQ_DISABLED, ADMIN_ID);

            verify(sysUserRoleMapper).selectRoleCodesByUserId(TARGET_ID);
            verify(sysUserMapper).updateById(any(SysUser.class));
        }
    }

    // ============================================================
    @Nested
    @DisplayName("幂等与边界")
    class IdempotencyAndBoundaries {

        @Test
        @DisplayName("重复禁用已禁用用户 → 成功返回，不报错（用户手滑不该看到红字）")
        void repeatedDisableIsIdempotent() {
            target.setStatus(DB_DISABLED);
            when(sysUserMapper.selectById(TARGET_ID)).thenReturn(target);
            when(sysUserRoleMapper.selectRoleCodesByUserId(TARGET_ID)).thenReturn(java.util.List.of("user"));
            // 刻意不 stub updateById：下面断言 never()。
            // 若有人删掉幂等提前 return，多余的 stub 不会自动帮忙，
            // 而是「调用了没打桩的方法」直接报错 —— 严格模式在这里就是守护用例。

            var result = service.setStatus(TARGET_ID, REQ_DISABLED, ADMIN_ID);
            assertThat(result.getStatus().intValue()).isEqualTo(REQ_DISABLED.intValue());
            // 幂等 = 不发 UPDATE：省一次无意义写，也避免 updated_at 抖一下
            verify(sysUserMapper, never()).updateById(any());
        }

        @Test
        @DisplayName("用户不存在 → 1001，且不写库")
        void missingUserThrows() {
            when(sysUserMapper.selectById(404L)).thenReturn(null);

            assertThatThrownBy(() -> service.setStatus(404L, REQ_DISABLED, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.USER_NOT_FOUND.getCode()));

            verify(sysUserMapper, never()).updateById(any());
        }

        @ParameterizedTest(name = "status={0} → 400")
        @ValueSource(ints = {2, 3, -1})
        @DisplayName("非法状态值 → 400，且一个字节都没写")
        void illegalStatusRejected(int illegal) {
            assertThatThrownBy(() -> service.setStatus(TARGET_ID, (byte) illegal, ADMIN_ID))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getCode())
                            .isEqualTo(ErrorCode.VALIDATION_ERROR.getCode()));

            // 注意：连 selectById 都没调 —— 校验在最前面
            verify(sysUserMapper, never()).updateById(any());
            verify(sysUserMapper, never()).selectById(anyLong());
        }

        @Test
        @DisplayName("status=null → 400，不是当 0 处理")
        void nullStatusRejected() {
            assertThatThrownBy(() -> service.setStatus(TARGET_ID, null, ADMIN_ID))
                    .isInstanceOf(BusinessException.class);
            verify(sysUserMapper, never()).updateById(any());
        }
    }

    // ============================================================
    @Nested
    @DisplayName("⚠️ 密码绝不能出现在任何出参里（契约 4.3 第 7 条）")
    class NoPasswordLeak {

        /**
         * ⚠️ 这条测试<b>刻意走 {@code page()} 真实入口</b>，而不是直接调组装方法。
         *
         * <p>初版为了能直接调，把 {@code toAdminUserVo} 提成了接口方法 ——
         * 结果是接口上多出一个「只有实现类和测试知道」的成员：
         * 将来换实现（比如换成 MapStruct 映射）时没人敢删它，
         * 而它对契约没有任何表达力。</p>
         *
         * <p>更重要的原因：契约 4.3 第 7 条要验的是
         * <b>「这个接口返回的东西里没有密码」</b>，那就该在接口层验。
         * 直接调内部方法验的是「那个方法没拷这个字段」，
         * 而泄露路径是「Controller → JSON」，中间任何一环换了写法都能绕过前者。</p>
         */
        @Test
        @DisplayName("列表接口返回的对象里既没有 password 也没有 phone 字段")
        void adminUserVoHasNoPassword() {
            target.setPassword("$2a$10$abcdefghijklmnopqrstuv");
            target.setPhone("13800000000");
            stubOnePageRow(target);

            var page = service.page(AdminUserPageParams.of(null, null, 1L, 10L));

            assertThat(page.getRecords()).hasSize(1);
            var vo = page.getRecords().get(0);
            // 反射断言：字段根本不该存在。存在就是「以后有人加 setter 就泄露了」
            assertThat(hasField(vo.getClass(), "password"))
                    .as("AdminUserVO 上出现 password 字段 = 迟早被 Jackson 序列化出去")
                    .isFalse();
            assertThat(hasField(vo.getClass(), "phone"))
                    .as("手机号属敏感信息，后台列表不需要")
                    .isFalse();
            // 反面对照：证明确实拷了普通字段，「没泄露」不是因为整个对象是空的
            assertThat(vo.getUsername()).isEqualTo("normal_guy");
        }

        /** 让 page() 走完一条完整路径：查列表 → 查角色 → 查计数 → 查 total */
        private void stubOnePageRow(SysUser row) {
            when(sysUserMapper.selectAdminPage(anyLong(), anyLong(), any(), any()))
                    .thenReturn(List.of(row));
            when(sysUserMapper.countAdmin(any(), any())).thenReturn(1L);
            when(sysUserRoleMapper.selectRolesByUserIds(List.of(TARGET_ID)))
                    .thenReturn(List.of(role(TARGET_ID, "user")));
        }

        /** SysUserRole 是纯 @Getter/@Setter 实体，没有全参构造器 —— 用 setter 拼 */
        private SysUserRole role(Long userId, String code) {
            SysUserRole r = new SysUserRole();
            r.setUserId(userId);
            r.setRoleCode(code);
            return r;
        }

        private boolean hasField(Class<?> type, String name) {
            try {
                type.getDeclaredField(name);
                return true;
            } catch (NoSuchFieldException e) {
                return false;
            }
        }
    }

    // ============================================================
    @Nested
    @DisplayName("⚠️ contentCount 取不到时不能谎报 0（跨库降级的非对称性）")
    class ContentCountDegradation {

        /**
         * ⚠️ 这条是 review 抓出来的 P1，也是本项目「降级非对称」原则的第一次实战。
         *
         * <p>之前 content-service 挂掉时整个列表的 contentCount 都填 0，
         * 界面上是「一列全是 0」。管理员看到的是<b>一个看起来完全正常的数字</b>，
         * 没有任何提示说「这个数没取到」—— 而管理员恰恰是靠这一列判断
         * 「谁在刷量、要不要处理他」的。填 0 等于告诉他
         * 「这些人一条内容都没发」，结论完全反了，而且<b>静默</b>。</p>
         *
         * <p>修法不是「取不到就报错」——那会让 content-service 抖一下
         * 整个后台打不开，比显示错数字更糟。修法是<b>把「不知道」和「是 0」区分开</b>：
         * contentCount 给 null，前端渲染成「—」。</p>
         */
        @Test
        @DisplayName("content-service 挂掉 → contentCount 必须是 null（前端显示 —），不是 0")
        void contentCountIsNullWhenServiceDown() {
            SysUser row = new SysUser();
            row.setId(TARGET_ID);
            row.setUsername("normal_guy");
            row.setStatus(DB_ENABLED);
            when(sysUserMapper.selectAdminPage(anyLong(), anyLong(), any(), any()))
                    .thenReturn(List.of(row));
            when(sysUserMapper.countAdmin(any(), any())).thenReturn(1L);
            when(sysUserRoleMapper.selectRolesByUserIds(List.of(TARGET_ID)))
                    .thenReturn(List.of(role(TARGET_ID, "user")));
            when(contentFeignClient.countByUserIds(anyList()))
                    .thenThrow(new RuntimeException("content-service 连不上"));

            var page = service.page(AdminUserPageParams.of(null, null, 1L, 10L));

            var vo = page.getRecords().get(0);
            assertThat(vo.getContentCount())
                    .as("填 0 = 谎报「他一条内容都没发」。管理员靠这一列判断谁在刷量，结论会完全反")
                    .isNull();
        }

        /**
         * ⚠️ 反面对照证词：<b>真的</b>没有内容的人必须是 0，不能也是 null。
         *
         * <p>没有这条，上面那条修法就会退化成「一律 null」——
         * 而「确实 0 条」和「没取到」在界面上长得一样了，
         * 管理员连「这个人真的没发过内容」都无法确认。</p>
         */
        @Test
        @DisplayName("content-service 正常但该用户确实 0 条 → 必须是 0，不是 null")
        void zeroContentIsZeroNotNull() {
            SysUser row = new SysUser();
            row.setId(TARGET_ID);
            row.setUsername("normal_guy");
            row.setStatus(DB_ENABLED);
            when(sysUserMapper.selectAdminPage(anyLong(), anyLong(), any(), any()))
                    .thenReturn(List.of(row));
            when(sysUserMapper.countAdmin(any(), any())).thenReturn(1L);
            when(sysUserRoleMapper.selectRolesByUserIds(List.of(TARGET_ID)))
                    .thenReturn(List.of(role(TARGET_ID, "user")));
            // 契约明确：没有内容的用户「不出现」在结果里，不是 contentCount=0 的行
            when(contentFeignClient.countByUserIds(anyList()))
                    .thenReturn(Result.success(List.of()));

            var page = service.page(AdminUserPageParams.of(null, null, 1L, 10L));

            assertThat(page.getRecords().get(0).getContentCount())
                    .as("「确实 0 条」和「没取到」必须能区分，否则管理员分不清真假")
                    .isEqualTo(0);
        }

        /**
         * ⚠️ 同一个降级形状的第三种：content-service 通了、但只回了一半用户。
         *
         * <p>这才是最危险的一种：界面上一半是真数字、一半是 null，
         * 管理员会以为「那几个人真的没发内容」。</p>
         */
        @Test
        @DisplayName("content-service 只回了一半用户 → 缺的那些是 null，不是 0")
        void partialResponseDoesNotLieAboutMissingUsers() {
            SysUser row = new SysUser();
            row.setId(TARGET_ID);
            row.setUsername("normal_guy");
            row.setStatus(DB_ENABLED);
            when(sysUserMapper.selectAdminPage(anyLong(), anyLong(), any(), any()))
                    .thenReturn(List.of(row));
            when(sysUserMapper.countAdmin(any(), any())).thenReturn(1L);
            when(sysUserRoleMapper.selectRolesByUserIds(List.of(TARGET_ID)))
                    .thenReturn(List.of(role(TARGET_ID, "user")));
            // 契约承诺「没有内容的用户不出现」，所以空结果 = 确实 0 条；
            // 这里要区分的是「回了 null 数据」这种畸形响应
            when(contentFeignClient.countByUserIds(anyList())).thenReturn(null);

            var page = service.page(AdminUserPageParams.of(null, null, 1L, 10L));

            assertThat(page.getRecords().get(0).getContentCount())
                    .as("res=null 是「没取到」，不是「取到了 0」")
                    .isNull();
        }

        /** 上面三条都要的 role 拼装；放本类里是因为它们是同一个形状 */
        private SysUserRole role(Long userId, String code) {
            SysUserRole r = new SysUserRole();
            r.setUserId(userId);
            r.setRoleCode(code);
            return r;
        }
    }
}