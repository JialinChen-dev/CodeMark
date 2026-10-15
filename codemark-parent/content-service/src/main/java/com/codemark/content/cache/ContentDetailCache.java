package com.codemark.content.cache;

import com.codemark.common.config.CacheProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 内容详情缓存：读 / 写 / 删三动作（A5 / A6），只管这一份缓存。
 *
 * <p>
 * Cache-Aside：读 miss 由业务回源后 put，写路径只删不写。
 * Redis 故障一律 fail-open（E6/E8）：读返回 null 当 miss，写删吞异常。
 * {@code codemark.cache.content.enabled=false} 时三动作全部 no-op（B6 逃生阀）。
 * </p>
 */
@Slf4j
public class ContentDetailCache implements ContentCacheEvictor {

    /** 可读、可按前缀定位；不含 userId（per-user 缓存今天不做，E13） */
    static final String KEY_PREFIX = "codemark:content:detail:";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final CacheProperties props;

    public ContentDetailCache(StringRedisTemplate redis, ObjectMapper mapper, CacheProperties props) {
        this.redis = redis;
        this.mapper = mapper;
        this.props = props;
    }

    /** TTL 基础值，业务层不直接感知配置类 */
    public Duration baseTtl() {
        return Duration.ofMinutes(props.getTtlMinutes());
    }

    /** A12：关缓存时启动喊一声，别让「为什么每次都回源」变成悬案 */
    void logIfDisabled() {
        if (!props.isEnabled()) {
            log.info("内容详情缓存已通过 codemark.cache.content.enabled=false 关闭（B6 逃生阀）");
        }
    }

    /** 读。miss / 任何异常 → null（当 miss 回源），绝不抛；开关关闭不发网络请求 */
    @Nullable
    public <T> T get(Long contentId, Class<T> type) {
        if (!props.isEnabled()) {
            return null;
        }
        try {
            String json = redis.opsForValue().get(key(contentId));
            if (json == null) {
                return null;
            }
            return mapper.readValue(json, type);
        } catch (Exception e) {
            log.warn("详情缓存读取失败，按 miss 回源 contentId={} reason={}", contentId, e.getMessage());
            return null;
        }
    }

    /** 写。TTL = 传入基础值 + 随机向上偏移（E3）；异常吞掉；开关关闭 no-op */
    public void put(Long contentId, Object value, Duration ttl) {
        if (!props.isEnabled()) {
            return;
        }
        try {
            redis.opsForValue().set(key(contentId), mapper.writeValueAsString(value), jittered(ttl));
        } catch (Exception e) {
            log.warn("详情缓存写入失败（可容忍，下次读回源）contentId={} reason={}", contentId, e.getMessage());
        }
    }

    /** 删。异常吞掉，返回 false 报告失败（分级日志在监听器）；开关关闭 no-op */
    @Override
    public boolean evict(Long contentId) {
        if (!props.isEnabled()) {
            return true;
        }
        try {
            redis.delete(key(contentId));
            return true;
        } catch (Exception e) {
            log.warn("详情缓存删除失败 contentId={} reason={}", contentId, e.getMessage());
            return false;
        }
    }

    /** 偏移只向上 ∈ [基础值, 基础值+上限)；设 0 时精确等于基础值 */
    private Duration jittered(Duration base) {
        int jitterMinutes = props.getTtlJitterMinutes();
        if (jitterMinutes <= 0) {
            return base;
        }
        long extraSeconds = ThreadLocalRandom.current().nextLong(jitterMinutes * 60L);
        return base.plusSeconds(extraSeconds);
    }

    private static String key(Long contentId) {
        return KEY_PREFIX + contentId;
    }
}
