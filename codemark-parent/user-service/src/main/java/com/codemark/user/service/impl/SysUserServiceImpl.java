package com.codemark.user.service.impl;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
import com.codemark.common.utils.JwtUtils;
import com.codemark.user.dto.LoginRequest;
import com.codemark.user.dto.RegisterRequest;
import com.codemark.user.dto.UserUpdate;
import com.codemark.user.entity.SysUser;
import com.codemark.user.entity.SysUserRole;
import com.codemark.user.mapper.SysUserMapper;
import com.codemark.user.mapper.SysUserRoleMapper;
import com.codemark.user.service.SysUserService;
import com.codemark.user.vo.LoginVO;
import com.codemark.user.vo.UserProfileVO;
import com.codemark.user.vo.UserPublicVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 用户表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Slf4j
@Service
public class SysUserServiceImpl extends ServiceImpl<SysUserMapper, SysUser> implements SysUserService {

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private SysUserRoleMapper sysUserRoleMapper;

    @Autowired
    private JwtUtils jwtUtils;

    /** content-service 的内部统计接口（契约 1.6 的数据源）。失败降级为 0，见 applyPublishedStats */
    @Autowired
    private ContentFeignClient contentFeignClient;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /**
     * 注册
     *
     * @param request 注册请求
     */
    @Override
    public void register(RegisterRequest request) {
        // 校验用户名是否已存在
        if (findByUsername(request.getUsername()) != null) {
            throw new BusinessException(ErrorCode.USERNAME_DUPLICATED);
        }

        // 校验手机号是否已存在
        if (request.getPhone() != null && findByPhone(request.getPhone()) != null) {
            throw new BusinessException(ErrorCode.PHONE_DUPLICATED);
        }

        // 密码加密
        String encodedPassword = passwordEncoder.encode(request.getPassword());

        // 保存用户
        SysUser user = new SysUser();
        user.setUsername(request.getUsername());
        user.setPassword(encodedPassword);
        user.setPhone(request.getPhone());
        user.setNickname(request.getNickname());
        user.setStatus((byte) 1); // 正常状态
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        sysUserMapper.insert(user);

        // 分配默认角色（普通用户）
        SysUserRole userRole = new SysUserRole();
        userRole.setUserId(user.getId());
        userRole.setRoleCode("user");
        userRole.setCreatedAt(LocalDateTime.now());
        userRole.setUpdatedAt(LocalDateTime.now());
        sysUserRoleMapper.insert(userRole);
    }

    /**
     * 登录
     *
     * @param request 登录请求
     * @return Token
     */
    @Override
    public LoginVO login(LoginRequest request) {
        SysUser user = findByUsername(request.getUsername());
        if (user == null) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }

        if (user.getStatus() != 1) {
            throw new BusinessException(ErrorCode.ACCOUNT_DISABLED);
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }

        // 生成 token：角色进 token 只是提示值，高危接口仍以数据库为准（网关二次校验）
        List<String> roles = getUserRoles(user.getId());
        if (roles == null || roles.isEmpty()) {
            roles = List.of(AuthHeaders.ROLE_USER);
        }
        String token = jwtUtils.generateToken(user.getId(), roles);

        LoginVO loginVO = new LoginVO();
        loginVO.setToken(token);
        loginVO.setUserId(user.getId());
        loginVO.setUsername(user.getUsername());
        loginVO.setNickname(user.getNickname());
        loginVO.setAvatar(user.getAvatar());
        loginVO.setRoles(roles);
        loginVO.setExpiresIn((int) jwtUtils.getExpireSeconds());

        return loginVO;
    }

    /**
     * 获取当前登录用户个人信息
     *
     * @param userId 用户 ID
     * @return 用户个人信息（不含密码）
     */
    @Override
    public UserProfileVO getProfile(Long userId) {
        SysUser user = this.getById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        UserProfileVO vo = new UserProfileVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        vo.setNickname(resolveNickname(user));
        vo.setAvatar(user.getAvatar());
        vo.setBio(user.getBio());
        vo.setCreatedAt(user.getCreatedAt());

        // 查询用户角色
        List<String> roles = sysUserRoleMapper.selectRoleCodesByUserId(userId);
        if (roles != null && !roles.isEmpty()) {
            vo.setRole(roles.get(0)); // 取第一个角色作为主角色
        } else {
            vo.setRole("user"); // 默认角色
        }

        return vo;
    }

    @Override
    public UserPublicVO getPublicProfile(Long userId) {
        SysUser user = this.getById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        // 逐字段显式拷贝，而不是 BeanUtils.copyProperties(user, vo) 之后删敏感字段：
        // 后者在将来给 SysUser 加列时会静默泄露新字段（加列的人不会想起这里还要删）。
        UserPublicVO vo = new UserPublicVO();
        vo.setId(user.getId());
        vo.setNickname(resolveNickname(user));
        vo.setAvatar(user.getAvatar());
        vo.setBio(user.getBio());
        applyPublishedStats(vo, userId);
        return vo;
    }

    /**
     * 从 content-service 取统计并回填；拿不到就填 0。
     *
     * <h3>为什么这里是 fail-open（降级为 0），而不是抛错</h3>
     * 这个接口服务于「内容详情页展示作者」，昵称头像才是主信息，统计是锦上添花。
     * content-service 抖一下不该让整块作者信息消失。
     *
     * <p>对照网关管理员路径的 fail-close：那边保护的是<b>权限</b>，
     * 出错时放行 = 越权；这边保护的是<b>展示</b>，出错时缺失 = 少两个数字。
     * 同样是「依赖挂了」，结论相反，因为出错的代价完全不同 ——
     * 判断依据永远是「保护的东西值多少」，而不是「要不要严格」。</p>
     */
    private void applyPublishedStats(UserPublicVO vo, Long userId) {
        vo.setContentCount(0);
        vo.setLikeCount(0);
        try {
            Result<List<ContentStatsVO>> res = contentFeignClient.getStats(List.of(userId));
            if (res == null || res.getData() == null) {
                return;
            }
            res.getData().stream()
                    .filter(s -> s != null && userId.equals(s.getUserId()))
                    .findFirst()
                    .ifPresent(s -> {
                        vo.setContentCount(s.getContentCount());
                        vo.setLikeCount(s.getLikeCount());
                    });
        } catch (Exception e) {
            // 保留 cause：否则线上只看到「统计是 0」，查不出是超时、404 还是序列化错
            log.warn("[1.6] 取用户内容统计失败，降级为 0。userId={}", userId, e);
        }
    }

    /**
     * 修改个人资料
     *
     * @param userId  用户 ID
     * @param request 更新请求（仅允许 nickname/avatar/bio）
     * @return 更新后的用户个人信息
     */
    @Override
    public UserProfileVO updateProfile(Long userId, UserUpdate request) {
        SysUser user = this.getById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        // 只更新允许的字段
        if (request.getNickname() != null) {
            user.setNickname(request.getNickname());
        }
        if (request.getAvatar() != null) {
            user.setAvatar(request.getAvatar());
        }
        if (request.getBio() != null) {
            user.setBio(request.getBio());
        }
        user.setUpdatedAt(LocalDateTime.now());

        this.updateById(user);

        return getProfile(userId);
    }

    /**
     * 根据用户名查找用户
     *
     * @param username 用户名
     * @return 用户信息
     */
    @Override
    public SysUser findByUsername(String username) {
        LambdaQueryWrapper<SysUser> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(SysUser::getUsername, username);
        return sysUserMapper.selectOne(queryWrapper);
    }

    /**
     * 根据手机号查找用户
     *
     * @param phone 手机号
     * @return 用户信息
     */
    @Override
    public SysUser findByPhone(String phone) {
        LambdaQueryWrapper<SysUser> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(SysUser::getPhone, phone);
        return sysUserMapper.selectOne(queryWrapper);
    }

    /**
     * 根据ID获取用户信息（供其他微服务调用）
     *
     * @param id 用户ID
     * @return 用户信息
     */
    @Override
    public SysUser getUserById(Long id) {
        return sysUserMapper.selectById(id);
    }

    /**
     * 根据用户ID获取昵称（供其他微服务调用）
     *
     * @param userId 用户ID
     * @return 用户昵称；<b>永远非 null</b>（用户不存在或昵称为空时给兜底值，
     *         理由见 {@link #resolveNickname}）
     */
    @Override
    public String getNickname(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        return user != null ? resolveNickname(user) : "未知用户";
    }

    /**
     * 批量获取用户昵称（供其他微服务调用）
     *
     * @param userIds 用户ID列表
     * @return 用户ID-昵称映射
     */
    @Override
    public Map<Long, String> getNicknamesByIds(List<Long> userIds) {
        Map<Long, String> nicknameMap = new HashMap<>();
        for (Long userId : userIds) {
            nicknameMap.put(userId, getNickname(userId));
        }
        return nicknameMap;
    }

    /**
     * 获取用户角色列表
     *
     * @param userId 用户ID
     * @return 角色列表
     */
    @Override
    public List<String> getUserRoles(Long userId) {
        return sysUserRoleMapper.selectRoleCodesByUserId(userId);
    }

    /**
     * 获取用户当前角色快照（第二层查库的数据源）
     *
     * <p>这里读的是数据库当前值，不是 token 里的声明值：
     * 管理员降权、账号禁用必须立刻生效，不能等 token 过期。</p>
     *
     * @param userId 用户ID
     * @return 角色快照；用户不存在或已禁用时 enabled=false
     */
    @Override
    public RoleSnapshot getRoleSnapshot(Long userId) {
        SysUser user = this.getById(userId);
        List<String> roles = sysUserRoleMapper.selectRoleCodesByUserId(userId);

        RoleSnapshot snapshot = new RoleSnapshot();
        snapshot.setUserId(userId);
        snapshot.setRoles(roles == null || roles.isEmpty() ? List.of(AuthHeaders.ROLE_USER) : roles);
        // status == 1 为正常，其余（0 禁用 / 已删除）一律视为不可用
        snapshot.setEnabled(user != null && user.getStatus() != null && user.getStatus() == 1);
        return snapshot;
    }

    /**
     * 批量用户简要信息（Day13 决策 5）：一次 IN 查询 + 投影裁列，
     * 无论调用方传多少个 id 都只有这 1 次往返 —— 循环里逐个查就是把
     * 调用方的 N+1 搬到这里。空入参卫语句：IN () 是 SQL 语法错误。
     */
    @Override
    public List<UserBriefVO> getBriefs(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return lambdaQuery()
                .select(SysUser::getId, SysUser::getNickname, SysUser::getAvatar)
                .in(SysUser::getId, ids)
                .list().stream()
                .map(SysUserServiceImpl::toBrief)
                .toList();
    }

    /**
     * 行→ VO 的唯一转换点（api.md 2.1 的 {@code AuthorBrief}）。
     *
     * <h3>🔴 为什么 nickname 必须兜底，不能原样透传</h3>
     * <p>契约把 {@code nickname} 定义成 {@code string}——<b>非空</b>。
     * 而库里确实存在 {@code nickname IS NULL} 的行：早期注册的
     * test / test2 / day10chk90177 / test4 这几个账号没填昵称。</p>
     *
     * <p>Day26 实测的事故链：这类用户发过评论 → 作者昵称带着 null 一路传到前端
     * → {@code CommentItem} 拿它取首字母 {@code nickname.slice(0, 1)} 抛错
     * → <b>整棵评论树渲染中断</b>：页面爆红，且此后返回首页、点发送、点展开<b>全部失效</b>。
     * 单条坏数据让整个页面不可用，而控制台报错指向的是 {@code ContentDetailView}
     * 的渲染函数（父组件），离真正的出错点隔着两层。</p>
     *
     * <p><b>兜底值选username 而不是固定文案</b>：用户在页面上看到的是
     * 「这个账号的名字」，而 {@code username} 是唯一非空的标识。
     * 写死「未知用户」会让多个这类账号在评论区重名，看起来像同一个人。</p>
     *
     * <p>⚠️ 空串与纯空白同样要兜 —— {@code isBlank} 一起判。
     * 「兜 null 不兜空串」是最常见的半吊子修法：库里换个方式写进去就又崩一次。</p>
     */
    private static UserBriefVO toBrief(SysUser user) {
        UserBriefVO vo = new UserBriefVO();
        vo.setId(user.getId());
        vo.setNickname(resolveNickname(user));
        vo.setAvatar(user.getAvatar());
        return vo;
    }

    /** 昵称缺失时的兜底：username（非空列），再兜一个常量 —— 绝不返回 null。 */
    private static String resolveNickname(SysUser user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return (user.getUsername() != null && !user.getUsername().isBlank())
                ? user.getUsername()
                : "用户" + user.getId();
    }
}
