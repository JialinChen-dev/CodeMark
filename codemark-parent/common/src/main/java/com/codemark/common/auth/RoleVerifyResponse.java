package com.codemark.common.auth;

import lombok.Data;

/**
 * 内部角色校验接口的响应体（网关解析用）。
 *
 * <p>形状与 {@code Result<RoleSnapshot>} 完全一致（code / msg / data），
 * 但这里必须有 setter —— {@code Result} 只有 getter，Jackson 反序列化不了，
 * 网关侧拿它会得到全 null 的对象。内部接口改用这个 DTO 解析。</p>
 */
@Data
public class RoleVerifyResponse {

    private Integer code;

    private String msg;

    private RoleSnapshot data;

    public boolean isSuccessful() {
        return code != null && code == 200 && data != null;
    }
}
