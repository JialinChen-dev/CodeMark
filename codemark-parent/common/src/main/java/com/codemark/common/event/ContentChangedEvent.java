package com.codemark.common.event;

import com.codemark.common.cache.CacheChangeType;

/**
 * 领域事件：内容变了。事务方法内只发事件、不碰 Redis，
 * 删缓存的时机由 CacheInvalidationListener 在事务提交后决定（E2）。
 *
 * @param contentId  变更的内容 id
 * @param changeType 决定删失败时的日志级别（WARN vs ERROR + 告警）
 */
public record ContentChangedEvent(Long contentId, CacheChangeType changeType) {
}
