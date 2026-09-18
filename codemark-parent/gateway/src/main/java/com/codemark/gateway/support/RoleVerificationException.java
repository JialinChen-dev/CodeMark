package com.codemark.gateway.support;

/**
 * 角色二次校验失败。
 *
 * <p>单独定义一个类型是为了让过滤器能精确区分「校验失败」和「下游业务异常」：
 * 前者必须 fail-close（拒绝），后者不该被吞成 403。</p>
 */
public class RoleVerificationException extends RuntimeException {

    public RoleVerificationException(String message) {
        super(message);
    }

    public RoleVerificationException(String message, Throwable cause) {
        super(message, cause);
    }
}
