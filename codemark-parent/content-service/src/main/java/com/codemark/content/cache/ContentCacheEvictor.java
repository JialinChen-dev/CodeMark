package com.codemark.content.cache;

/**
 * 详情缓存的失效窄接口：监听器只需要「删掉某个 id」，
 * 测试替身不必实现读 / 写 / TTL 全套。
 */
public interface ContentCacheEvictor {

    /**
     * 删缓存。实现须吞掉 Redis 故障（E6 fail-open），
     * 返回 false 表示删失败，由监听器按变更类型分级记日志（§4.5）。
     */
    boolean evict(Long contentId);
}
