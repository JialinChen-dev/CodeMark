package com.codemark.user.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户资料返回对象 - 对应 api.md 1.3 /me & 1.7 /profile 响应
 *
 * <p>字段严格按契约定义，不含 password。
 * role 为单字符串 "user"/"admin"，不是列表。</p>
 *
 * @author codemark
 * @since 2026-09-10
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UserProfileVO {
    /** 用户 ID，雪花算法生成，序列化为字符串（JacksonConfig 已统一处理） */
    private Long id;

    /** 用户名，唯一 */
    private String username;

    /** 昵称 */
    private String nickname;

    /** 头像 URL */
    private String avatar;

    /** 个人简介 */
    private String bio;

    /** 角色：user / admin */
    private String role;

    /** 注册时间 */
    private LocalDateTime createdAt;
}
