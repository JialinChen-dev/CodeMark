package com.codemark.common.cache;

/**
 * 缓存变更类型，决定删缓存失败时的日志级别（§4.5）：
 * LIKE_COUNT 失败可容忍 → WARN；REVIEW 关乎可见性 → ERROR 告警。
 * 新增写路径必须在这里加值，漏加 = 那条路径悄悄不失效。
 */
public enum CacheChangeType {

    /** 点赞数变更。失败可容忍：TTL 到期自愈 */
    LIKE_COUNT,

    /** 评论数变更（Day33 通道 C）。失败同样可容忍：TTL 到期自愈 */
    COMMENT_COUNT,

    /** 审核变更（通过 / 下架）。失败必须 ERROR + 告警 */
    REVIEW
}
