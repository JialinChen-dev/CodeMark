package com.codemark.user.controller;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.user.dto.LoginRequest;
import com.codemark.user.dto.RegisterRequest;
import com.codemark.user.dto.UserUpdate;
import com.codemark.user.entity.SysUser;
import com.codemark.user.service.SysUserService;
import com.codemark.user.vo.LoginVO;
import com.codemark.user.vo.UserProfileVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 用户管理控制器
 *
 * @author codemark
 * @since 2026-09-10
 */
@Tag(name = "用户管理", description = "用户注册、登录、信息管理")
@RestController
@RequestMapping("/api/user")
public class SysUserController {

    @Autowired
    private SysUserService sysUserService;

    /**
     * 用户注册
     * 对应 api.md 1.1
     */
    @Operation(summary = "用户注册", description = "用户名/手机号注册，密码BCrypt加密存储")
    @PostMapping("/register")
    public Result<Void> register(@Valid @RequestBody RegisterRequest request) {
        sysUserService.register(request);
        return Result.success();
    }

    /**
     * 用户登录
     * 对应 api.md 1.2
     */
    @Operation(summary = "用户登录", description = "用户名/手机号+密码登录，返回JWT token")
    @PostMapping("/login")
    public Result<LoginVO> login(@Valid @RequestBody LoginRequest request) {
        LoginVO loginVO = sysUserService.login(request);
        return Result.success(loginVO);
    }

    /**
     * 获取当前登录用户信息
     * 对应 api.md 1.3
     */
    @Operation(summary = "获取当前登录用户信息", description = "返回当前用户的个人资料")
    @GetMapping("/me")
    public Result<UserProfileVO> getCurrentUser() {
        Long userId = UserContextHolder.getUserId();
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        UserProfileVO profile = sysUserService.getProfile(userId);
        return Result.success(profile);
    }

    /**
     * 修改个人资料
     * 对应 api.md 1.7
     */
    @Operation(summary = "修改个人资料", description = "更新昵称、头像、简介，禁止修改密码/角色等")
    @PutMapping("/profile")
    public Result<UserProfileVO> updateProfile(@Valid @RequestBody UserUpdate request) {
        Long userId = UserContextHolder.getUserId();
        if (userId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        UserProfileVO profile = sysUserService.updateProfile(userId, request);
        return Result.success(profile);
    }

    /**
     * 根据用户ID获取昵称（供其他微服务调用）
     * 对应 api.md 1.4
     */
    @Operation(summary = "根据用户ID获取昵称", description = "供其他微服务调用，获取用户昵称")
    @GetMapping("/{userId}/nickname")
    public Result<String> getNickname(@PathVariable Long userId) {
        String nickname = sysUserService.getNickname(userId);
        return Result.success(nickname);
    }

    /**
     * 批量获取用户昵称（供其他微服务调用）
     * 对应 api.md 1.5
     */
    @Operation(summary = "批量获取用户昵称", description = "供其他微服务调用，批量获取用户昵称")
    @PostMapping("/nicknames")
    public Result<Map<Long, String>> getNicknames(@RequestBody List<Long> userIds) {
        Map<Long, String> nicknames = sysUserService.getNicknamesByIds(userIds);
        return Result.success(nicknames);
    }
    /**
     * 检查用户名占用
     *
     */
    @GetMapping("/check")
    public Result<Boolean> checkUserName(@RequestParam String username){
        SysUser user = sysUserService.findByUsername(username);
        if(user != null){
            return Result.success(false);
        }
        return Result.success(true);
    }
}
