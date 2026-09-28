package com.codemark.user.service;

import com.codemark.user.dto.LoginRequest;
import com.codemark.user.dto.RegisterRequest;
import com.codemark.user.dto.UserUpdate;
import com.codemark.user.entity.SysUser;
import com.codemark.user.vo.LoginVO;
import com.codemark.user.vo.UserProfileVO;
import com.codemark.user.vo.UserPublicVO;

import java.util.Map;

/**
 * 用户表 服务类
 *
 * @author codemark
 * @since 2026-09-10
 */
public interface SysUserService {

    /**
     * 注册
     *
     * @param request 注册请求
     */
    void register(RegisterRequest request);

    /**
     * 登录
     *
     * @param request 登录请求
     * @return Token
     */
    LoginVO login(LoginRequest request);

    /**
     * 获取当前登录用户个人信息
     * 对应 api.md 1.3 GET /api/user/me
     *
     * @param userId 用户 ID
     * @return 用户个人信息（不含密码）
     */
    UserProfileVO getProfile(Long userId);

    /**
     * 获取用户公开信息
     * 对应 api.md 1.6 GET /api/user/users/{userId}
     *
     * <p>与 {@link #getProfile(Long)} 的关键差异：这是<b>匿名可见</b>的公开接口，
     * 返回窄 VO（不含 username / role / createdAt），
     * 统计只算已发布内容（避免用数量差反推待审核稿件数）。</p>
     *
     * @param userId 用户 ID
     * @return 用户公开信息 + 已发布内容统计
     */
    UserPublicVO getPublicProfile(Long userId);

    /**
     * 修改个人资料
     * 对应 api.md 1.7 PUT /api/user/profile
     *
     * @param userId  用户 ID
     * @param request 更新请求（仅允许 nickname/avatar/bio）
     * @return 更新后的用户个人信息
     */
    UserProfileVO updateProfile(Long userId, UserUpdate request);

    /**
     * 根据用户名查找用户
     *
     * @param username 用户名
     * @return 用户信息
     */
    SysUser findByUsername(String username);

    /**
     * 根据手机号查找用户
     *
     * @param phone 手机号
     * @return 用户信息
     */
    SysUser findByPhone(String phone);

    /**
     * 根据ID获取用户信息（供其他微服务调用）
     *
     * @param id 用户ID
     * @return 用户信息
     */
    SysUser getUserById(Long id);

    /**
     * 根据用户ID获取昵称（供其他微服务调用）
     *
     * @param userId 用户ID
     * @return 用户昵称
     */
    String getNickname(Long userId);

    /**
     * 批量获取用户昵称（供其他微服务调用）
     *
     * @param userIds 用户ID列表
     * @return 用户ID-昵称映射
     */
    Map<Long, String> getNicknamesByIds(java.util.List<Long> userIds);

    /**
     * 获取用户角色列表
     *
     * @param userId 用户ID
     * @return 角色列表
     */
    java.util.List<String> getUserRoles(Long userId);

    /**
     * 获取用户当前角色快照（含账号是否可用），供网关二次校验
     *
     * @param userId 用户ID
     * @return 角色快照，用户不存在时 enabled=false
     */
    com.codemark.common.auth.RoleSnapshot getRoleSnapshot(Long userId);

    /**
     * 批量查用户简要信息（id/nickname/avatar），供内容服务组装 author 字段
     * （api.md 2.1 AuthorBrief 的数据源，Day13 决策 5）。
     *
     * <p>投影只取三列，密码/手机号等敏感字段在 SQL 层就被裁掉；
     * 入参为空直接回空表；不存在的 id 静默跳过，由调用方降级占位。</p>
     *
     * @param ids 用户ID列表
     * @return 简要信息列表（顺序不保证，调用方按 id 取用）
     */
    java.util.List<com.codemark.common.feign.UserBriefVO> getBriefs(java.util.List<Long> ids);

}
