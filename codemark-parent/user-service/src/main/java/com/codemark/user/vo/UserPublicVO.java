package com.codemark.user.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 用户公开信息（api.md 1.6 {@code GET /api/user/users/{userId}}）。
 * 显式构造窄 VO 而不"先展开内部对象再删敏感字段"：将来给 {@code SysUser} 加列（如 phone、email）时
 * 新字段不会静默泄露，想暴露必须有人主动来加（白名单优于黑名单）。
 * 与 1.3 {@code /me} 的区别是不含 username / role / createdAt —— 匿名接口暴露用户名等于给撞库提供账号清单。
 */
@Data
@Schema(name = "UserPublicVO", description = "用户公开信息（匿名可见，不含私有字段）")
public class UserPublicVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "用户ID（Long → JSON 字符串）")
    private Long id;

    @Schema(description = "昵称")
    private String nickname;

    @Schema(description = "头像地址")
    private String avatar;

    @Schema(description = "个人简介")
    private String bio;

    @Schema(description = "已发布内容数（只统计 status=1）")
    private Integer contentCount;

    @Schema(description = "已发布内容获赞总数（只统计 status=1）")
    private Integer likeCount;
}
