package com.codemark.user.service.impl;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentCountRow;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.user.dto.AdminUserPageParams;
import com.codemark.user.dto.AdminUserStatusDTO;
import com.codemark.user.dto.AdminUserVO;
import com.codemark.user.entity.SysUser;
import com.codemark.user.entity.SysUserRole;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.service.UserAdminService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台用户管理实现（Day24，契约 4.3 / 4.4）：4.3 用户列表 + 4.4 启用/禁用。
 * status 的方向在库里与契约里相反，转换只发生在 {@code toDbStatus} 一处（陷阱说明见其注释）。
 */
@Slf4j
@Service
public class UserAdminServiceImpl implements UserAdminService {

    /**
     * 数据库侧：正常。
     *
     * <p>
     * ⚠️ 与契约的 4.4 相反，注释写在这里就是为了让任何人改动它时先看一眼。
     * </p>
     */
    public static final byte DB_STATUS_ENABLED = 1;

    /** 数据库侧：禁用 */
    public static final byte DB_STATUS_DISABLED = 0;

    /** 契约侧：0 = 正常 */
    public static final byte REQ_STATUS_ENABLED = 0;

    /** 契约侧：1 = 禁用 */
    public static final byte REQ_STATUS_DISABLED = 1;

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final ContentFeignClient contentFeignClient;

    public UserAdminServiceImpl(SysUserMapper sysUserMapper,
            SysUserRoleMapper sysUserRoleMapper,
            ContentFeignClient contentFeignClient) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.contentFeignClient = contentFeignClient;
    }

    // ============================================================
    // 4.4 启用 / 禁用
    // ============================================================

    /**
     * ⚠️ 写错的后果特别隐蔽：{@code setStatus(request.getStatus())} 一行就够，
     * 管理员点「禁用」把 1 写进库 —— 登录校验看 1 是正常，
     * 于是「禁用」让账号<b>更能用了</b>；而「启用」写 0，
     * 用户下次登录被拒 1004，被管理员自己锁在门外。<b>全程 200，没有一条日志。</b>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public AdminUserStatusDTO setStatus(Long userId, Byte reqStatus, Long operatorId) {
        // ---- 1. 参数校验放最前面 ----
        // 非法值连 selectById 都不该发：早失败早省一次往返，
        // 而且这样「非法输入」与「用户不存在」的错误不会因为查询顺序而互换。
        if (reqStatus == null
                || (reqStatus != REQ_STATUS_ENABLED && reqStatus != REQ_STATUS_DISABLED)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "用户状态只能是 0（正常）或 1（禁用）");
        }
        boolean disabling = reqStatus == REQ_STATUS_DISABLED;

        SysUser target = sysUserMapper.selectById(userId);
        if (target == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        // ---- 2. 两条约束：只在「禁用」时生效 ----
        //
        // ⚠️ 为什么不放在「启用」也生效：
        // 「启用一个已被禁用的管理员」不会造成锁死，拦它只会让恢复流程更难走。
        // 万一真的出现两个管理员互相禁用，恢复的唯一办法是直接改库 ——
        // 那时候没人会想到「哦要先解除我自己的禁用才行」。
        if (disabling) {
            if (userId.equals(operatorId)) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "不能禁用自己");
            }
            if (isAdmin(userId)) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "不能禁用其他管理员");
            }
        }

        // ---- 3. 幂等：重复禁用已禁用用户直接返回，不报错 ----
        //
        // 用户手滑连点两下不该看到红字。而且这里 return 之前<b>不发 UPDATE</b>：
        // 省一次无意义的写，也避免 updated_at 抖一下。
        byte targetDb = toDbStatus(reqStatus);
        Byte currentDb = target.getStatus();
        if (currentDb != null && currentDb == targetDb) {
            return new AdminUserStatusDTO(userId, (int) reqStatus);
        }

        // ---- 4. 只写 status 一个字段 ----
        //
        // ⚠️ 刻意**不**用 target.setStatus(...) + updateById(target)：
        // target 是 selectById 读回来的完整实体，写回时会把 nickname/avatar/bio
        // 一起原样提交 —— 那是读-改-写。管理员禁用账号的同一瞬间用户正在改昵称，
        // 两边都返回成功，后写的把先写的覆盖掉，全程没有任何报错。
        //
        // 对照：ContentCommentServiceImpl 的软删就是这么写的。
        // 用 patch 对象还有个附带好处：updated_at 交给 MP 的 FieldFill 自动填，
        // 不必在这里手动 set —— 两套机制并存时，迟早有一处忘记更新。
        SysUser patch = new SysUser();
        patch.setId(userId);
        patch.setStatus(targetDb);
        sysUserMapper.updateById(patch);

        return new AdminUserStatusDTO(userId, (int) reqStatus);
    }

    /**
     * 契约语义 → 数据库语义。<b>全类唯一的转换点。</b>
     * 本类的做法：转换只发生在这里一处；返回给前端的一律是契约语义。
     *
     * <p>
     * 写成静态方法是为了让「方向」这件事在代码里是一个具名的东西，
     * 而不是散落两处的 {@code 1 - x}。后者读代码的人无法判断它在翻什么。
     * </p>
     *
     * <h3>⚠️ 本类第一号陷阱：status 的方向在库里和在契约里是反的</h3>
     * <table border="1">
     * <caption>同一个字段，两套取值</caption>
     * <tr>
     * <th></th>
     * <th>正常</th>
     * <th>禁用</th>
     * </tr>
     * <tr>
     * <td>数据库 {@code sys_user.status}</td>
     * <td><b>1</b></td>
     * <td>0</td>
     * </tr>
     * <tr>
     * <td>契约 4.4 请求体 {@code status}</td>
     * <td><b>0</b></td>
     * <td>1</td>
     * </tr>
     * </table>
     *
     * <p>
     * 为什么会反：库里那个 {@code 1=正常} 是自研时随手定的
     * （登录校验里 {@code status != 1} 就拒绝），没有语义；
     * 而 4.4 是前端已经写完并联调过的接口，{@code {status: 0}} 表示正常。
     * 两边都没错，合起来就是反向。
     * </p>
     */
    private static byte toDbStatus(byte contractStatus) {
        return contractStatus == REQ_STATUS_DISABLED ? DB_STATUS_DISABLED : DB_STATUS_ENABLED;
    }

    /** 数据库语义 → 契约语义（列表接口用）。与 {@link #toDbStatus} 严格互逆。 */
    private static int toContractStatus(byte dbStatus) {
        return dbStatus == DB_STATUS_DISABLED ? REQ_STATUS_DISABLED : REQ_STATUS_ENABLED;
    }

    private boolean isAdmin(Long userId) {
        List<String> roles = sysUserRoleMapper.selectRoleCodesByUserId(userId);
        return roles != null && roles.contains(AuthHeaders.ROLE_ADMIN);
    }

    // ============================================================
    // 4.3 用户列表
    // ============================================================

    @Override
    public PageVO<AdminUserVO> page(AdminUserPageParams params) {
        long offset = params.offset();
        long size = params.size();

        List<SysUser> users = sysUserMapper.selectAdminPage(offset, size, params.keyword(), params.dbStatus());
        if (users == null || users.isEmpty()) {
            // 空列表时连 COUNT 都不发 —— 跟评论列表同一个道理。
            // 一页正好翻到底时 total 只需要告诉前端"没有下一页"，
            // 少一条 SQL 在后台高频操作下是白捡的。
            return PageVO.of(List.of(), countAdmin(params.keyword(), params.dbStatus()),
                    params.page(), size);
        }

        List<Long> ids = users.stream().map(SysUser::getId).toList();

        // ---- 角色：一次 IN 查完，绝不循环里逐个查 ----
        Map<Long, String> roleByUserId = rolesOf(ids);

        // ---- contentCount：一次 GROUP BY，跨库走 content-service 内部接口 ----
        // 口径是「该作者名下的全部内容」，含待审核与已下架 —— 与公开标签数（只数已发布）刻意不同。
        CountResult counts = contentCounts(ids);

        List<AdminUserVO> records = new ArrayList<>(users.size());
        for (SysUser u : users) {
            records.add(toAdminUserVo(u,
                    roleByUserId.getOrDefault(u.getId(), AuthHeaders.ROLE_USER),
                    counts.valueOf(u.getId())));
        }

        return PageVO.of(records, countAdmin(params.keyword(), params.dbStatus()), params.page(), size);
    }

    /**
     * 内容计数的取值结果，<b>能区分「确实 0 条」和「没取到」</b>。
     *
     * <p>
     * 初版是一个裸的 {@code Map}，取不到时调用方 {@code getOrDefault(id, 0)} ——
     * 于是「content-service 挂了」和「这个人真的没发过内容」在界面上
     * <b>长得一模一样</b>，都是 0。
     * </p>
     *
     * <h3>为什么这个区分是必须的（review 抓出来的 P1）</h3>
     * <p>
     * 管理员看这一列的用途是「谁在刷量、要不要处理他」。
     * 填 0 等于告诉他「这些人一条内容都没发」，
     * 结论<b>完全反了</b>，而且界面上没有任何异常提示。
     * 这类「静默的错误事实」比接口报错危险得多：
     * 报错会被人看见，填 0 只会被人<b>当成结论</b>。
     * </p>
     *
     * <p>
     * 那为什么不 fail-close（取不到就整个接口报错）？
     * 因为 content-service 抖一下会让整个后台用户列表打不开，
     * 而「看不到这一列」比「看到错的这一列」影响小 ——
     * 管理员还有其他手段（点进详情）能查到。
     * <b>降级非对称：装饰性字段可降级，业务事实不可降级成占位值。</b>
     * 这与 {@code LikeStatusAssembler} 的同一条原则是一回事：
     * 那边是「它挂了只该让按钮不高亮」，不能把 {@code likeCount} 填 0。
     * </p>
     */
    private record CountResult(Map<Long, Integer> counts, boolean available) {

        /** 取某个用户的计数：取不到就 null（前端渲染成「—」），绝不谎报 0 */
        Integer valueOf(Long userId) {
            return available ? counts.getOrDefault(userId, 0) : null;
        }

        static CountResult ok(Map<Long, Integer> counts) {
            return new CountResult(counts, true);
        }

        static CountResult unavailable() {
            return new CountResult(Map.of(), false);
        }
    }

    /**
     * 内容计数。取不到就返回 {@link CountResult#unavailable()}，
     * <b>而不是全填 0</b>（理由见 {@link CountResult} 的类注释）。
     *
     * <p>
     * 与 {@code SysUserServiceImpl.applyPublishedStats} 看着像同一个决定，
     * 其实是<b>不同</b>的：那边保护的是「个人主页的装饰性统计」，
     * 填 0 顶多是主页上少几个数字；这边是「管理员做处置决定的依据」，
     * 填 0 会让人做出错误的处置决定。同一个 {@code catch} 里，
     * 降级到什么程度取决于「这个数字错了会有人据此行动吗」。
     * </p>
     */
    private CountResult contentCounts(List<Long> userIds) {
        Map<Long, Integer> map = new HashMap<>();
        try {
            Result<List<ContentCountRow>> res = contentFeignClient.countByUserIds(userIds);
            if (res == null || res.getData() == null) {
                log.warn("[4.3] 内容计数响应为空，整列按「不可用」处理（不填 0）。userIds={}", userIds);
                return CountResult.unavailable();
            }
            for (ContentCountRow r : res.getData()) {
                map.put(r.getUserId(), r.getContentCount());
            }
        } catch (Exception e) {
            log.warn("[4.3] 取内容计数失败，整列按「不可用」处理（不填 0）。userIds={}", userIds, e);
            return CountResult.unavailable();
        }
        return CountResult.ok(map);
    }

    /**
     * 出参组装：逐字段显式拷贝。
     *
     * <p>
     * 与 {@code getPublicProfile} 同一个理由：{@code BeanUtils.copyProperties}
     * 之后删敏感字段的做法，会在将来给 SysUser 加列时静默泄露 ——
     * 加列的人不会想起这里还要删一行。
     * </p>
     *
     * <p>
     * 顺带：出参类型 {@link AdminUserVO} 上<b>根本没有</b> password / phone 字段，
     * Jackson 想泄露也找不到 getter。
     * </p>
     *
     * <p>
     * ⚠️ 这个方法是 private，测试<b>不直接调它</b>，而是走 {@link #page} 这条真实入口 ——
     * 「为了能测而把组装方法提成接口」会让接口多出一个只有实现和测试知道的成员，
     * 将来换实现时它就成了没人敢删的包袱。契约 4.3 第 7 条要验的是
     * <b>接口返回的东西里没有密码</b>，那就该在接口层验。
     * </p>
     */
    private AdminUserVO toAdminUserVo(SysUser user, String role, Integer contentCount) {
        AdminUserVO vo = new AdminUserVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setNickname(user.getNickname());
        vo.setAvatar(user.getAvatar());
        vo.setStatus(toContractStatus(
                user.getStatus() == null ? DB_STATUS_ENABLED : user.getStatus()));
        vo.setRole(role);
        vo.setContentCount(contentCount);
        vo.setCreatedAt(user.getCreatedAt() == null ? null : TS.format(user.getCreatedAt()));
        return vo;
    }

    private Map<Long, String> rolesOf(List<Long> userIds) {
        Map<Long, String> map = new HashMap<>();
        for (SysUserRole r : sysUserRoleMapper.selectRolesByUserIds(userIds)) {
            // 一个人可能同时有 user 和 admin，取 admin（更宽的那个）
            boolean isAdmin = AuthHeaders.ROLE_ADMIN.equals(r.getRoleCode());
            String cur = map.get(r.getUserId());
            if (isAdmin || cur == null) {
                map.put(r.getUserId(), r.getRoleCode());
            }
        }
        return map;
    }

    private long countAdmin(String keyword, Byte dbStatus) {
        Long n = sysUserMapper.countAdmin(keyword, dbStatus);
        return n == null ? 0L : n;
    }
}