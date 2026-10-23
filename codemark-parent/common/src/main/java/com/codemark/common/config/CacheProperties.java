package com.codemark.common.config;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 详情缓存配置（前缀 {@code codemark.cache.content}）。
 * 改字段名 / 前缀会让 RedisPropertyBindingTest 变红。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@ConfigurationProperties("codemark.cache.content")
public class CacheProperties {

    /** 逃生阀（B6）：关闭后行为与无缓存完全一致 */
    private boolean enabled = true;

    /** TTL 基础值（分钟），实际过期 = 基础值 + 随机向上偏移 */
    private int ttlMinutes = 30;

    /** TTL 向上偏移上限（分钟），防同批 key 同时到期雪崩（E3） */
    private int ttlJitterMinutes = 3;

    // —— Day27 L1（Caffeine 本地缓存）——

    /** L1 容量硬上限，防 OOM 红线（B8）；装配时校验 ≥ 1 */
    private int localMaximumSize = 1000;

    /** L1 过期秒数（expireAfterWrite），它就是跨实例一致性窗口（B7）；必须短于 Redis 基础 TTL */
    private int localTtlSeconds = 30;

    // —— Day30 空值缓存（防穿透）——

    /** 空值标记 TTL（秒），必须远小于 ttlMinutes；默认 5 分钟 */
    private int nullTtlSeconds = 300;

    /** 空值缓存逃生阀：关闭只退防穿透，不影响正常缓存 */
    private boolean nullCacheEnabled = true;
}
