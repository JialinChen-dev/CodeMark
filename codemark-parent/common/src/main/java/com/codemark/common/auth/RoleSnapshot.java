package com.codemark.common.auth;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 某一时刻用户角色的权威快照（来自数据库，不是来自 token）。
 *
 * <p>用途：管理员被降权 / 普通用户被提权后，旧 token 里的角色声明会滞后到过期为止。
 * 网关对高危路径查库拿这个快照，权力变更立即生效。</p>
 */
@Data
public class RoleSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long userId;

    /** 当前真实角色，永不为 null */
    private List<String> roles = new ArrayList<>();

    /** 账号是否可用（未禁用、未注销） */
    private boolean enabled = true;

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }
}
