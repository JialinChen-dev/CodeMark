package com.codemark.common.feign;

import lombok.Data;

/**
 * 后台用户列表的内容计数行（跨库传输用，契约 4.3）。
 *
 * <p>⚠️ 定义在 common 而不是各自的服务里：它是<b>跨服务的契约</b>，
 * 两边各写一份的话，改了一边另一边不会编译报错，只在运行时字段悄悄变 null。</p>
 *
 * <p>字段名用驼峰直接对应 SQL 的 {@code AS userId / AS contentCount} ——
 * MyBatis 的 {@code map-underscore-to-camel-case} 解决的是
 * {@code user_id → userId}，而显式起别名比依赖那条全局配置更清楚。</p>
 */
@Data
public class ContentCountRow {

    private Long userId;

    /**
     * 该用户名下的<b>全部</b>内容数（含待审核与已下架）。
     *
     * <p>刻意与公开标签的「已发布内容数」不是同一个口径（契约 4.3 第 6 条）：
     * 管理员要看到全部，普通用户只能看到已发布。</p>
     */
    private Integer contentCount;
}