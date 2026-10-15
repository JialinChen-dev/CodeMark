package com.codemark.user.dto;

/**
 * 启用/禁用用户的出参（契约 4.4）。
 *
 * <p>⚠️ {@code status} 是<b>契约语义</b>（0 正常 / 1 禁用），
 * 原样回显前端传进来的值，不做反向转换 ——
 * 前端拿到 {@code 1} 就显示「已禁用」，回 {@code 0} 会让界面显示反。</p>
 */
public class AdminUserStatusDTO {

    private Long id;
    private Integer status;

    public AdminUserStatusDTO() {
    }

    public AdminUserStatusDTO(Long id, Integer status) {
        this.id = id;
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }
}