package com.codemark.common.auth;

import java.util.List;

/**
 * 鉴权相关的请求头契约。
 *
 * <p>网关与业务服务必须共用这一份定义：名字写死在两个地方，迟早会漂移，
 * 而漂移的表现是「下游拿不到 userId」这种不报错的静默失败。</p>
 */
public final class AuthHeaders {

    private AuthHeaders() {
    }

    /** 标准授权头 */
    public static final String AUTHORIZATION = "Authorization";

    /** Bearer 前缀，含尾部空格，长度 7 */
    public static final String BEARER_PREFIX = "Bearer ";

    /** 可信用户 ID，只能由网关写入 */
    public static final String X_USER_ID = "X-User-Id";

    /** 角色列表，逗号分隔 */
    public static final String X_USER_ROLES = "X-User-Roles";

    /** 角色是否经过查库二次校验：true 表示权威，false 表示来自 token 声明 */
    public static final String X_ROLES_VERIFIED = "X-Roles-Verified";

    /**
     * 必须在网关侧清除后再重写的头。
     *
     * <p>只要客户端能自己带上这些头，而又不清理，就等于把身份开关交给了调用方。
     * HttpHeaders 的读写是大小写不敏感的，但 remove 是按名字精确匹配的，
     * 所以常见的大小写/简写变体都要列出来。</p>
     */
    public static final List<String> FORGEABLE_HEADERS = List.of(
            X_USER_ID,
            "X-Uid",
            "X-Userid",
            "X-UserId",
            "x-user-id",
            X_USER_ROLES,
            "X-User-Role",
            "X-Role",
            "X-Roles",
            X_ROLES_VERIFIED
    );

    public static final String ROLE_ADMIN = "admin";
    public static final String ROLE_USER = "user";
}
