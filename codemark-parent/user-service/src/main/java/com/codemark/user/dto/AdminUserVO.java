package com.codemark.user.dto;

/**
 * 后台用户列表的出参（契约 4.3）。
 *
 * <p>⚠️ <b>这里刻意没有 password / phone 两个字段</b>。
 * 不是「查出来再删掉」，而是<b>出参类型上根本不存在</b> ——
 * 后者才是能长期生效的做法，将来给 SysUser 加列也不会顺带泄露。</p>
 */
public class AdminUserVO {

    private Long id;
    private String username;
    private String nickname;
    private String avatar;
    /** 0 正常 1 禁用（契约语义，<b>不是</b>库里那个反向的 status） */
    private Integer status;
    /** user | admin */
    private String role;
    /** 该用户名下的全部内容数，含待审核与已下架 */
    private Integer contentCount;
    /** 注册时间 */
    private String createdAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getAvatar() {
        return avatar;
    }

    public void setAvatar(String avatar) {
        this.avatar = avatar;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public Integer getContentCount() {
        return contentCount;
    }

    public void setContentCount(Integer contentCount) {
        this.contentCount = contentCount;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }
}