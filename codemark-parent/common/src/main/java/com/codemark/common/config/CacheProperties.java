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
}
