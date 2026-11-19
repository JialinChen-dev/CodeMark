package com.codemark.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 网关限流阈值配置（Day34 T4 的「阈值真源」）。
 *
 * <p>阈值必须能从配置改，不能写死在 Java 方法里 —— Day35 压测后只改配置、不改代码。
 * 默认值是跑通链路的示意值，不是最终容量。</p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "codemark.sentinel.flow")
public class SentinelFlowProperties {

    /** route 级（content-service 整条路由）每个统计窗口内允许的请求数 */
    private double routeCount = 400;

    /** API 分组级（详情页）每个统计窗口内允许的请求数 */
    private double detailCount = 80;

    /** API 分组级在窗口内允许的突发额度 */
    private int detailBurst = 20;

    /** 统计窗口（秒），与 Retry-After 必须对齐 */
    private long intervalSec = 1;
}
