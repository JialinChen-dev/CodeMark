package com.codemark.common.feign;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.io.Serializable;

/**
 * 用户简要信息的跨服务契约（api.md 2.1 的 {@code AuthorBrief} 数据源）。
 *
 * <p>内容服务组装 author 字段、将来评论/通知服务组装发送者时都用它。
 * 刻意只有三个字段：投影在 user-service 侧就裁掉 password/phone 等列，
 * 跨服务边界上根本没有「忘记脱敏」的机会 —— 白名单思想和 DTO 一样，
 * 属于让敏感数据不可表达，而不是拦截它。</p>
 */
@Data
@Schema(name = "UserBriefVO", description = "用户简要信息（跨服务契约）")
public class UserBriefVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "用户ID（Long → JSON 字符串）")
    private Long id;

    @Schema(description = "昵称")
    private String nickname;

    @Schema(description = "头像地址")
    private String avatar;
}
