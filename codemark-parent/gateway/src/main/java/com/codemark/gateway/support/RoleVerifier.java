package com.codemark.gateway.support;

import com.codemark.common.auth.RoleSnapshot;
import reactor.core.publisher.Mono;

/**
 * 角色二次校验器（第二层）。
 *
 * <p>为什么需要它：JWT 是无状态的，管理员被降权、普通用户被提权之后，
 * 旧 token 里的角色声明会一直有效到过期为止。高危路径必须以数据库为准。</p>
 *
 * <p>失败约定：实现要么返回快照，要么以 {@link RoleVerificationException} 结束，
 * 不允许返回「空」让调用方自己猜。</p>
 */
public interface RoleVerifier {

    /**
     * 查询用户当前真实角色。
     *
     * @param userId 用户 ID
     * @return 角色快照；出错时以 {@link RoleVerificationException} 终止
     */
    Mono<RoleSnapshot> load(Long userId);
}
