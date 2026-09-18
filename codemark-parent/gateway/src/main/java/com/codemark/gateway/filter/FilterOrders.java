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

    /** 鉴权：早于限流（Day34 Sentinel 用 0 附近）与路由转发 */
    public static final int AUTH = -100;
}
