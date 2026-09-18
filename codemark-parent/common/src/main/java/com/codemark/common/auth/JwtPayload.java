package com.codemark.common.auth;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 解析 JWT 后的载荷。
 *
 * <p>注意：roles 只是「签发那一刻」的声明，不是当前权限。
 * 管理员路径必须用 {@link RoleSnapshot} 查库复核，见网关的二次校验。</p>
 */
@Data
public class JwtPayload {

    private Long userId;

    /** 永不为 null，无角色时为空列表 */
    private List<String> roles = new ArrayList<>();

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }
}
