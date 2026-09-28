package com.codemark.user.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户资料返回对象 - 对应 api.md 1.3 /me & 1.7 /profile 响应
 *
 * <p>字段严格按契约定义，不含 password。
 * role 为单字符串 "user"/"admin"，不是列表。</p>
 *
 * <p>⚠️ 这里<b>不能</b>加 {@code @JsonInclude(NON_NULL)}（Day14 移除）。
 * 契约 api.md 1.3 写的是 {@code avatar | string | null}、{@code bio | string | null} ——
 * 字段存在且值为 null，和字段压根不出现，是两件事。加了 NON_NULL 之后 null 字段
 * 会被整个省略，前端拿到的是 {@code undefined} 而不是 {@code null}，
 * 而前端 TS 类型声明的是 {@code avatar: string | null} —— 类型在撒谎。
 * 实测：新注册用户调 /me 拿到的响应体里完全没有 avatar / bio 两个键。</p>
 *
 * <p>全项目只有这一处加过 NON_NULL，其余 VO 都没有，所以移除不会破坏既有约定。</p>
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

    /** 角色：user / admin */
    private String role;

    /** 注册时间 */
    private LocalDateTime createdAt;
}
