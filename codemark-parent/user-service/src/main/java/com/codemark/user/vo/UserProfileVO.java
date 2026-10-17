package com.codemark.user.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户资料返回对象 - 对应 api.md 1.3 /me & 1.7 /profile 响应。字段严格按契约定义，不含 password。
 * ⚠️ 这里<b>不能</b>加 {@code @JsonInclude(NON_NULL)}（Day14 移除）：契约 api.md 1.3 写的
 * {@code avatar | string | null} 等要求字段存在且值为 null，NON_NULL 会让前端拿到
 * {@code undefined} 而 TS 类型声明的是 {@code string | null}（全项目仅此一处加过，移除不破坏既有约定）。
 *
 * @author codemark
 * @since 2026-09-10
 */
@Data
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

    /** 角色：user / admin（单字符串，不是列表） */
    private String role;

    /** 注册时间 */
    private LocalDateTime createdAt;
}
