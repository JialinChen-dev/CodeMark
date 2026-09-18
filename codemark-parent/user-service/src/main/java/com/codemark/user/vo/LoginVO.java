package com.codemark.user.vo;

import lombok.Data;

import java.util.List;

/**
 * 登录返回对象
 * 对应 api.md 1.2 /api/user/login 响应
 *
 * @author codemark
 * @since 2026-09-10
 */
@Data
public class LoginVO {
    /** JWT 访问令牌 */
    private String token;

    /** 用户 ID */
    private Long userId;

    /** 用户名 */
    private String username;

    /** 昵称 */
    private String nickname;

    /** 头像 URL */
    private String avatar;

    /** 角色列表 */
    private List<String> roles;

    /** 过期时间（秒） */
    private Integer expiresIn;
}
