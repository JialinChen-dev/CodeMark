package com.codemark.user.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 用户公开信息（api.md 1.6 {@code GET /api/user/users/{userId}}）。
 *
 * <h3>为什么只有 6 个字段，而且每个都手写</h3>
 * 契约明确要求：<b>显式构造，不要"先展开内部对象再删敏感字段"</b>。
 * 后者的问题在于——将来有人给 {@code SysUser} 实体加一列（比如 phone、email），
 * 他不会想起这个公开接口还要多删一个字段，于是新字段<b>静默泄露</b>给所有人。
 *
 * <p>用独立的窄 VO，新增列默认<b>不出现</b>在这里。想暴露必须有人主动来加，
 * 而这个"主动来加"的动作会被上面那条测试盯住（白名单优于黑名单）。</p>
 *
 * <p>与 1.3 {@code /me} 的区别：不含 username / role / createdAt。
 * 这是匿名可访问的公开接口，暴露用户名等于给撞库提供账号清单。</p>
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
