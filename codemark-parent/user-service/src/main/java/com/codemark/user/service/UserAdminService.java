package com.codemark.user.service;

import com.codemark.user.dto.AdminUserPageParams;
import com.codemark.user.dto.AdminUserStatusDTO;
import com.codemark.user.dto.AdminUserVO;
import com.codemark.common.result.PageVO;

/**
 * 后台用户管理（Day24，契约 4.3 / 4.4）。
 *
 * <p><b>注意这层只管「能不能改」，不管「谁在改」</b> ——
 * 「是不是管理员」由 {@code AdminAuthGuard} 判，Service 拿到的 operatorId 已经是被验过的。</p>
 */
public interface UserAdminService {

    /**
     * 后台用户列表（契约 4.3）。
     *
     * <p>返回 {@code username}（管理需要），但<b>绝不返回 password / phone</b>。</p>
     */
    PageVO<AdminUserVO> page(AdminUserPageParams params);

    /**
     * 启用/禁用用户（契约 4.4）。
     *
     * <p>⚠️ 入参出参都是<b>契约语义</b>：{@code 0=正常 1=禁用}，
     * 与库里 {@code sys_user.status}（{@code 1=正常 0=禁用}）<b>方向相反</b>，
     * 转换只在实现里做一次。</p>
     */
    AdminUserStatusDTO setStatus(Long userId, Byte status, Long operatorId);
}