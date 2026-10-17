package com.codemark.content.dto;

import com.codemark.common.exception.BusinessException;
import com.codemark.common.exception.ErrorCode;
import com.codemark.common.utils.UserContext;

/**
 * 契约 1.9 的查询条件：三态判定收敛后的<b>最终入参</b>。
 * 收敛成一个不可变对象后，{@code status} 字段<b>只有一种含义</b>：
 * 就是那个要进 {@code WHERE} 的值，谁也绕不过去。
 */
public record MineContentsQuery(Long authorId, Integer status) {

    /** 已发布。看别人时 status 被强制成这个值，不能靠调用方自觉不传 */
    public static final int STATUS_PUBLISHED = 1;

    /**
     * 为什么判定结果是一个对象，而不是散在 Controller 里的三个变量：
     * 这个接口的危险在于「同一条路径要服务三种语义」——看自己的全部（含待审核）、
     * 看自己的某个状态、看别人的（只能已发布）。判定散在 Controller 里，
     * 就没人能保证「进 SQL 的 status 到底是请求值还是被强制过的值」，
     * 强制逻辑和取数逻辑之间隔一层人肉约定，最容易漂移。
     *
     * <p>
     * 越权必须在 SQL 层，不能在结果层：先查全部再 {@code filter(status == 1)}，
     * 分页的 {@code total} 就是过滤前的数 —— total=10 却只渲染 3 条，页数是错的，
     * 不报错只是数字对不上，比越权本身更隐蔽。把 status 钉进 SQL，total 和 records 天然同源。
     * </p>
     *
     * 三态判定（契约 1.9 表）：
     *
     * <ol>
     * <li>不传 {@code userId} → 查当前登录者的全部内容，{@code status} 生效；未登录 401。</li>
     * <li>{@code userId} 是自己 → 同上。</li>
     * <li>{@code userId} 是别人 → <b>强制只给已发布</b>，{@code status} 被忽略；不要求登录。</li>
     * </ol>
     *
     * <p>
     * 匿名时任何非空 userId 都会落进第 3 条（{@code equals(null)} 恒为 false），
     * 这正是「匿名也能逛别人主页」的实现方式 —— 不需要额外的匿名分支。
     * </p>
     *
     * <h3>「status 被忽略」的边界（契约没写，这里定死）</h3>
     * <p>
     * 契约说看别人时 status「被忽略」，但忽略的是<b>合法值</b>：
     * {@code status=0} 会被换成 1，而 {@code status=3} 仍然是 400。
     * 理由与「userId 非法必须 400」同源 —— 越界 status 是<b>无效请求</b>不是
     * 被降级的请求，静默忽略会让它看起来像「筛了但没结果」，而实际拿到的是
     * 已发布列表，这正是我们在 userId 上反对的静默语义篡改。
     * 顺带一提：契约 0.6 的「非法值当未传」只约束 {@code page}/{@code size}，
     * 不适用主体参数与枚举参数。
     * </p>
     *
     * @param requester   当前登录者，匿名（绕过网关直连或公开路径未带 token）时为 null
     * @param userIdParam 契约里的 {@code userId} 查询参数（string）
     * @param statusParam 契约里的 {@code status} 查询参数
     */
    public static MineContentsQuery resolve(UserContext requester, String userIdParam, String statusParam) {
        Long currentUserId = requester == null ? null : requester.getUserid();
        Integer status = enumStatus(statusParam);
        Long requested = strictUserId(userIdParam);

        if (requested == null || requested.equals(currentUserId)) {
            return new MineContentsQuery(requireLogin(currentUserId), status);
        }
        return new MineContentsQuery(requested, STATUS_PUBLISHED);
    }

    /** 未登录就没有「我的内容」可言 —— 401，而不是返回空列表把「没权限」伪装成「没数据」 */
    private static Long requireLogin(Long currentUserId) {
        if (currentUserId == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return currentUserId;
    }

    /**
     * 空白视为未传（与分页参数同口径）；有值但非数字则是 400，不是 null。
     *
     * <p>
     * 为什么 userId 非法是 400 而不是「当未传」：项目现有的口径是
     * 「分页参数非法 = 当未传」（见 {@link PageParams}），因为 {@code page=abc}
     * 回退到第 1 页无害。但 userId 是<b>主体参数</b>不是取数参数：当未传会让它变成
     * 「看我自己的内容」，匿名时还会变成 401 —— 这是静默的语义篡改，
     * 调用方完全看不出来自己被换了个查询对象。取数参数可以宽容，主体参数必须严格。
     * </p>
     */
    private static Long strictUserId(String raw) {
        Long parsed = ParamParsers.longOrNull(raw);
        if (parsed != null || raw == null || raw.isBlank()) {
            return parsed;
        }
        throw new BusinessException(ErrorCode.PARAM_INVALID, "参数类型错误：userId（应为数字）");
    }

    /** status 是封闭枚举（0 待审核 / 1 已发布 / 2 已下架），不是开放字典，越界即 400 */
    private static Integer enumStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Integer parsed = ParamParsers.intOrNull(raw);
        if (parsed == null || parsed < 0 || parsed > 2) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, "参数值错误：status（应为 0/1/2）");
        }
        return parsed;
    }
}
