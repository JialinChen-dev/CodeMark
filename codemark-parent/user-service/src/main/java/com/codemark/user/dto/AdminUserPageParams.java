package com.codemark.user.dto;

import com.codemark.user.service.impl.UserAdminServiceImpl;

/**
 * 后台用户列表的分页与筛选参数（契约 4.3）。
 * 不复用别的分页对象：跨服务复用会让「status 语义相反」这件事在调用点完全看不出来 ——
 * 传进去的是查禁用，出来的却是查正常。status 方向说明见 {@code toDbStatus} 的注释。
 */
public record AdminUserPageParams(
        String keyword,
        Byte dbStatus,
        Long page,
        Long size) {

    public static final long MAX_SIZE = 50L;
    public static final long DEFAULT_PAGE = 1L;
    public static final long DEFAULT_SIZE = 10L;

    /**
     * 把请求参数归一化。非法值一律<b>当未传</b>而不是报错 ——
     * 后台是内部页面，一个手滑的 page=abc 不该弹 400 让管理员以为系统坏了。
     *
     * <p>
     * ⚠️ 未知 status 值（如 {@code "2"}、{@code "abc"}）当<b>不筛选</b>而不是
     * 「查不到任何东西」：审核员不会去填 2，真填了也不该看到「没有用户」这种
     * 像坏了的界面。
     * </p>
     */
    public static AdminUserPageParams of(String keyword, String status, Long page, Long size) {
        Long p = positive(page);
        Long s = positive(size);
        if (s != null && s > MAX_SIZE) {
            s = MAX_SIZE;
        }
        return new AdminUserPageParams(
                (keyword == null || keyword.isBlank()) ? null : keyword.trim(),
                toDbStatus(status),
                p == null ? DEFAULT_PAGE : p,
                s == null ? DEFAULT_SIZE : s);
    }

    /**
     * 契约 status（{@code 1=禁用}）→ 数据库 status（{@code 0=禁用}）。
     *
     * <p>
     * ⚠️ 为什么这里不能直接用契约语义的 status 去查库：库里 {@code sys_user.status}
     * 是 {@code 1=正常 0=禁用}，而契约 4.3/4.4 的 {@code status} 是 {@code 0=正常 1=禁用}
     * —— <b>方向相反</b>。所以归一化时必须在这里翻一次，Service 只面对已翻译过的值。
     * </p>
     *
     * <p>
     * ⚠️ 方向常量<b>直接引用</b> {@link UserAdminServiceImpl#DB_STATUS_ENABLED}
     * 而不是在这里再写一遍 {@code db = 0}：本文件初版写的是裸字面量，与 Service 的
     * {@code toDbStatus} 构成同一映射的<b>第二份定义</b>，两处只有行尾注释保护。
     * 而「库里改成 2=禁用」这种改动，改的人极可能只改 Service 忘了这里，失效表现是
     * <b>「筛选禁用用户返回了正常用户」——静默、全 200。</b>
     * </p>
     *
     * <p>
     * 只在这里翻一次，与 {@code UserAdminServiceImpl.toDbStatus} 是
     * <b>同一个映射的两个方向</b>：那边管写入，这边管查询。
     * 两处都引用 {@code DB_STATUS_*} 常量，不各自写裸字面量。
     * </p>
     *
     * <p>
     * 不传 {@code status} = <b>不筛选</b>（全部）。与 4.1 审核队列默认「只看待审核」
     * 不同：审核队列天然只关心待办，用户列表没有这种语义，默认当然是全部。
     * </p>
     */
    private static Byte toDbStatus(String status) {
        if (status == null || status.isBlank()) {
            return null; // 不筛选
        }
        String v = status.trim();
        if ("1".equals(v) || "true".equalsIgnoreCase(v)) {
            return UserAdminServiceImpl.DB_STATUS_DISABLED;
        }
        if ("0".equals(v) || "false".equalsIgnoreCase(v)) {
            return UserAdminServiceImpl.DB_STATUS_ENABLED;
        }
        return null; // 未知值 = 不筛选
    }

    /** 第 1 页 offset 是 0，不是 1。写错会跳过前 size 条，而 total 照常是全量数。 */
    public long offset() {
        return (page - 1) * size;
    }

    private static Long positive(Long v) {
        return (v == null || v < 1) ? null : v;
    }
}