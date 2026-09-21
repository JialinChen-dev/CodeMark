package com.codemark.gateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关鉴权配置。
 *
 * <p>公开路径不在配置里 —— 由 common 的 {@code PublicPaths} 单一事实源统一判定，
 * 与各服务内拦截器共享同一份规则。此前白名单写在 yml 里，曾因与控制器映射、
 * 路由谓词三方不一致而「从未生效」，这正是本类不再承载它的原因。</p>
 *
 * <p>deny by default：PublicPaths 没放行的一律要凭证。
 * 宁可新接口上线第一天报一堆 401，也不能让它裸奔一天。</p>
 *
 * <p>路径匹配用 Ant 风格（{@code /api/admin/**}），
 * 绝不能用 {@code contains} —— 子串匹配可以被 {@code /api/user/login/../admin/audit} 绕过。</p>
 */
@Data
@ConfigurationProperties(prefix = "auth")
public class AuthProperties {

    /** 需要管理员角色的路径（Ant 风格），命中后走查库二次校验 */
    private List<String> adminPaths = new ArrayList<>();

    /** 放行 CORS 预检：OPTIONS 请求不带自定义头，不放行前端会报跨域错误 */
    private boolean allowOptions = true;

    /** 管理员路径是否查库二次校验；关闭则退化为只信 token 声明（仅应急） */
    private boolean roleVerificationEnabled = true;

    /** 二次校验超时（毫秒），超时按失败处理 */
    private long roleVerifyTimeoutMs = 2000;

    /** 提供角色查询的服务名（经服务发现调用） */
    private String roleVerifyService = "user-service";

    /** 内部角色查询接口路径 */
    private String roleVerifyPath = "/internal/users/{userId}/roles";
}
