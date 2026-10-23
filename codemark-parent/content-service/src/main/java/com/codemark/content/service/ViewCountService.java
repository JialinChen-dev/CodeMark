package com.codemark.content.service;

import com.codemark.content.mapper.ContentMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 浏览量计数：Redis 绝对计数 + 10s 批量落库；Redis 失败回退 DB 原子自增。
 * 只服务浏览量，不抽点赞/评论底座（Day33 再做）。
 */
@Slf4j
@Service
public class ViewCountService {

    static final String KEY = "codemark:content:view:count";

    /** Redis 落后于 DB 基线时（重启/宕机回退后）原子重建并 +1，避免 put 覆盖并发增量。 */
    private static final DefaultRedisScript<Long> RECONCILE_AND_INCREMENT = new DefaultRedisScript<>(
            "local cur = tonumber(redis.call('HGET', KEYS[1], ARGV[1]) or '-1') "
                    + "local base = tonumber(ARGV[2]) "
                    + "if cur < base then redis.call('HSET', KEYS[1], ARGV[1], base) end "
                    + "return redis.call('HINCRBY', KEYS[1], ARGV[1], 1)",
            Long.class);

    private final StringRedisTemplate redis;
    private final ContentMapper contentMapper;

    public ViewCountService(StringRedisTemplate redis, ContentMapper contentMapper) {
        this.redis = redis;
        this.contentMapper = contentMapper;
    }

    /** 详情读 +1 并返回当前值；Redis 失败回退 DB。 */
    public int incrementAndGet(Long contentId, Integer dbBase) {
        int base = dbBase == null ? 0 : dbBase;
        try {
            return incrementInRedis(contentId, base);
        } catch (Exception e) {
            return fallbackToDb(contentId, base, e);
        }
    }

    private int incrementInRedis(Long contentId, int base) {
        String field = String.valueOf(contentId);
        Object current = redis.opsForHash().get(KEY, field);
        if (current == null || toLong(current) < base) {
            return reconcileAndIncrement(field, base);
        }
        return incrementExisting(field, base);
    }

    private int reconcileAndIncrement(String field, int base) {
        Long count = redis.execute(RECONCILE_AND_INCREMENT, List.of(KEY),
                field, String.valueOf(base));
        return count == null ? base + 1 : count.intValue();
    }

    private int incrementExisting(String field, int base) {
        Long count = redis.opsForHash().increment(KEY, field, 1L);
        return count == null ? base + 1 : count.intValue();
    }

    private int fallbackToDb(Long contentId, int base, Exception cause) {
        log.warn("浏览量 Redis 计数失败，回退 DB 自增 contentId={} reason={}",
                contentId, cause.getMessage());
        try {
            return contentMapper.incrementViewCount(contentId) > 0 ? base + 1 : base;
        } catch (Exception dbError) {
            log.warn("浏览量 DB 回退也失败（展示值可容忍）contentId={} reason={}",
                    contentId, dbError.getMessage());
            return base;
        }
    }

    /** 10s 批量落库；绝对计数 + 只增不减，失败下一轮重试。 */
    @Scheduled(initialDelayString = "${codemark.cache.content.view-flush-initial-delay-ms:10000}",
            fixedDelayString = "${codemark.cache.content.view-flush-interval-ms:10000}")
    public void scheduledFlush() {
        flush();
    }

    public void flush() {
        Map<Object, Object> counts = readCounts();
        counts.forEach(this::flushOne);
    }

    private Map<Object, Object> readCounts() {
        try {
            return redis.opsForHash().entries(KEY);
        } catch (Exception e) {
            log.warn("浏览量批量落库读取 Redis 失败，下一轮重试 reason={}", e.getMessage());
            return Collections.emptyMap();
        }
    }

    private void flushOne(Object field, Object value) {
        try {
            Long contentId = Long.valueOf(String.valueOf(field));
            contentMapper.updateViewCountIfGreater(contentId, (int) toLong(value));
        } catch (Exception e) {
            log.warn("浏览量落库失败 contentId={} reason={}", field, e.getMessage());
        }
    }

    private long toLong(Object value) {
        return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
    }
}
