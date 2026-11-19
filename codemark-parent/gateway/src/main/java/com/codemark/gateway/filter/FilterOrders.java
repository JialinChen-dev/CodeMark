package com.codemark.gateway.filter;

/**
 * 网关过滤器顺序常量。
 *
 * <p>不要在各过滤器里各写一个魔法值：Day10 加跨域、Day34 加 Sentinel 限流之后，
 * 三个过滤器的先后会变成玄学，而顺序错了的表现是「鉴权没生效」或「限流把 401 也限了」，
 * 都不会报错。</p>
 *
 * <p>约定：鉴权必须早于限流与路由转发（NettyRoutingFilter 为最低优先级）。</p>
 */
public final class FilterOrders {

    private FilterOrders() {
    }

    /** 鉴权：最早执行，未登录请求必须先拿到 401，而不是被限流成 429 */
    public static final int AUTH = -100;

    /**
     * 限流：晚于鉴权、早于路由转发。
     *
     * <p>用 -90 而不是 0：0 附近留给未来可能出现的路由级过滤器，
     * 免得加一个 order=0 的东西时限流顺序变成玄学。</p>
     */
    public static final int RATE_LIMIT = -90;
}
