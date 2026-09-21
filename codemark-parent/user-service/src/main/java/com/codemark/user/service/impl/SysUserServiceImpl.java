package com.codemark.user.service.impl;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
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
        vo.setNickname(user.getNickname());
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
     * @return 用户昵称
     */
    @Override
    public String getNickname(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        return user != null ? user.getNickname() : "未知用户";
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
}
