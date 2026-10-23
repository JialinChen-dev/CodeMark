package com.codemark.content.cache;

import com.codemark.common.config.CacheProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 内容详情缓存：读 / 写 / 删三动作（A5 / A6），只管这一份缓存。
 * Day27 起为两级：L1 Caffeine（进程内）→ L2 Redis → DB，失效删两层；
 * 跨实例时本类 evict 删不到其他实例的 L1，一致性窗口 = 本地 TTL（广播失效 Day30 后再议）。
 */
@Slf4j
public class ContentDetailCache implements ContentCacheEvictor {

    /** 可读、可按前缀定位；不含 userId（per-user 缓存今天不做，E13） */
    static final String KEY_PREFIX = "codemark:content:detail:";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final CacheProperties props;
    /** L1 本地缓存，key 与 L2 完全同名——失效路径能删对两层的前提 */
    private final Cache<String, ContentCachePayload> localCache;

    public ContentDetailCache(StringRedisTemplate redis, ObjectMapper mapper, CacheProperties props,
            Cache<String, ContentCachePayload> localCache) {
        this.redis = redis;
        this.mapper = mapper;
        this.props = props;
        this.localCache = localCache;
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

    /** 读。L1 命中 0 网络（B1）；异常按 miss（E6）；空标记返回 EMPTY，不回落 DB */
    public <T> CacheLookup<T> get(Long contentId, Class<T> type) {
        if (!props.isEnabled()) {
            return CacheLookup.miss();
        }
        // L1 命中即返回 copy，调用方改返回值碰不到缓存里的原件（B4 读时拷）
        ContentCachePayload hit = localCache.getIfPresent(key(contentId));
        if (hit != null && type.isInstance(hit)) {
            if (hit.isEmptyMarker()) {
                return props.isNullCacheEnabled() ? CacheLookup.empty() : CacheLookup.miss();
            }
            return CacheLookup.hit(type.cast(hit.copy()));
        }
        T value;
        try {
            String json = redis.opsForValue().get(key(contentId));
            if (json == null) {
                return CacheLookup.miss();
            }
            value = mapper.readValue(json, type);
        } catch (Exception e) {
            log.warn("详情缓存读取失败，按 miss 回源 contentId={} reason={}", contentId, e.getMessage());
            return CacheLookup.miss();
        }
        // 反序列化出 null（脏数据 "null"）与 miss 同义，不能包装成 HIT
        if (value == null) {
            return CacheLookup.miss();
        }
        // 空标记只写 L2：命中后直接 EMPTY，且绝不回填 L1（否则会挤占正常内容容量）
        if (value instanceof ContentCachePayload payload && payload.isEmptyMarker()) {
            return props.isNullCacheEnabled() ? CacheLookup.empty() : CacheLookup.miss();
        }
        // L2 命中回填 L1（B3）：存副本，miss 的 null 天然进不来（E4）；L1 不加 try-catch（E7）
        if (value instanceof ContentCachePayload payload) {
            localCache.put(key(contentId), payload.copy());
        }
        return CacheLookup.hit(value);
    }

    /** 写。先 L2 后 L1（E6 回填倒序），Redis 失败也照常回填 L1；TTL = 传入基础值 + 随机向上偏移（E3） */
    public void put(Long contentId, Object value, Duration ttl) {
        if (!props.isEnabled()) {
            return;
        }
        try {
            redis.opsForValue().set(key(contentId), mapper.writeValueAsString(value), jittered(ttl));
        } catch (Exception e) {
            log.warn("详情缓存写入失败（可容忍，下次读回源）contentId={} reason={}", contentId, e.getMessage());
        }
        // L1 读写不加 try-catch（E7）：进程内没有可降级的层；存 copy 防调用方持有引用改值（B4）
        if (value instanceof ContentCachePayload payload) {
            localCache.put(key(contentId), payload.copy());
        }
    }

    /** 空值缓存：只写 L2，TTL 必须短于正常值；写失败只记 WARN，不阻断 2001 */
    public void putEmpty(Long contentId) {
        if (!props.isEnabled() || !props.isNullCacheEnabled()) {
            return;
        }
        try {
            redis.opsForValue().set(key(contentId),
                    mapper.writeValueAsString(ContentCachePayload.emptyMarker()),
                    Duration.ofSeconds(props.getNullTtlSeconds()));
        } catch (Exception e) {
            log.warn("详情空值缓存写入失败（可容忍，下次仍会回源）contentId={} reason={}",
                    contentId, e.getMessage());
        }
    }

    /** 删。两层同删（B5）；L1 invalidate 恒成功不计入返回值，返回 false 仅代表 Redis 删失败；开关关闭 no-op */
    @Override
    public boolean evict(Long contentId) {
        if (!props.isEnabled()) {
            return true;
        }
        localCache.invalidate(key(contentId));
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
