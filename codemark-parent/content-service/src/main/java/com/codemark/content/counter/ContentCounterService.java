package com.codemark.content.counter;

import com.codemark.common.messaging.LikeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 点赞计数底座（Day33 通道 A 的 L1 心脏）。
 *
 * <p>三个 key 共用同一个 hash tag {@code {counter}}：单机无感，Redis Cluster 下避免 CROSSSLOT。</p>
 *
 * <p><b>cold 标记是正确性的关键</b>：Redis 重启后某个 contentId 的 field 不存在时，
 * 我们<b>只能从 0 起算</b>（事件是增量），但 Redis 里的 1 绝不能成为 DB 的写入来源 ——
 * 否则 flush 会把 42 覆盖成 1。所以缺 field 时同时打 cold 标记：
 * 读回退 DB、flush 跳过、对账按真相源修复后再摘标记。</p>
 *
 * <p><b>为什么不在消费端用 {@code COUNT(content_like)} 重建</b>：点赞行在发事件<b>之前</b>
 * 已插入，真相源 COUNT 已经包含本次事件；先 HSET=COUNT 再 +1 会把本次点赞双加。</p>
 *
 * <p>依赖方向：只依赖 Redis + Mapper，<b>不依赖</b> {@code ContentService} /
 * {@code InteractionFeignClient} —— 否则与 ContentServiceImpl 形成环，消费热路径也会有跨服务调用。</p>
 */
@Component
public class ContentCounterService {

    private static final Logger log = LoggerFactory.getLogger(ContentCounterService.class);

    public static final String LIKE_COUNT_KEY = "codemark:{counter}:like:count";
    public static final String LIKE_PROCESSED_KEY = "codemark:{counter}:like:processed";
    public static final String LIKE_COLD_KEY = "codemark:{counter}:like:cold";

    /**
     * 判重 + 计数 + cold 标记，必须原子。
     * <p>返回 {@code -1} 表示该 eventId 已处理过；{@code >=0} 是处理后的计数。
     * 计数不可能为负，所以 -1 不会与「计数刚好归零」撞车。</p>
     */
    private static final DefaultRedisScript<Long> APPLY_LIKE = new DefaultRedisScript<>("""
            if redis.call('ZADD', KEYS[2], 'NX', ARGV[3], ARGV[2]) == 0 then
                return -1
            end
            if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
                redis.call('SADD', KEYS[3], ARGV[1])
            end
            local cur = tonumber(redis.call('HGET', KEYS[1], ARGV[1]) or '0')
            local nxt = cur + tonumber(ARGV[4])
            if nxt < 0 then nxt = 0 end
            redis.call('HSET', KEYS[1], ARGV[1], nxt)
            return nxt
            """, Long.class);

    private final StringRedisTemplate redisTemplate;

    public ContentCounterService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 应用一条点赞事件。
     *
     * @return 处理后的计数；{@code -1} 表示重复事件已跳过
     * @throws IllegalArgumentException 事件字段非法（坏消息，不 ack）
     */
    public Long apply(LikeEvent event) {
        validate(event);
        Long result = redisTemplate.execute(APPLY_LIKE,
                List.of(LIKE_COUNT_KEY, LIKE_PROCESSED_KEY, LIKE_COLD_KEY),
                String.valueOf(event.contentId()),
                String.valueOf(event.eventId()),
                String.valueOf(event.occurredAt()),
                String.valueOf(event.delta()));
        if (result == null) {
            throw new IllegalStateException("点赞计数脚本返回空：contentId=" + event.contentId());
        }
        return result;
    }

    /** 是否处于 cold（Redis 值不可作为 DB 写入来源，读应回退 DB） */
    public boolean isCold(Long contentId) {
        return Boolean.TRUE.equals(redisTemplate.opsForSet()
                .isMember(LIKE_COLD_KEY, String.valueOf(contentId)));
    }

    /** 只读 Redis 计数；field 不存在返回 null（调用方回退 DB） */
    public Integer countOf(Long contentId) {
        Object value = redisTemplate.opsForHash().get(LIKE_COUNT_KEY, String.valueOf(contentId));
        if (value == null) {
            return null;
        }
        return Integer.valueOf(String.valueOf(value));
    }

    /** flush 用：一次拿全量计数（当前 33 条量级；上万改 HSCAN） */
    public Map<Long, Integer> allCounts() {
        Map<Object, Object> raw = redisTemplate.opsForHash().entries(LIKE_COUNT_KEY);
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> counts = new LinkedHashMap<>(raw.size());
        raw.forEach((key, value) ->
                counts.put(Long.valueOf(String.valueOf(key)), Integer.valueOf(String.valueOf(value))));
        return counts;
    }

    /** flush / 对账用：cold 名单（这批 Redis 值不可信） */
    public Set<Long> coldIds() {
        Set<String> members = redisTemplate.opsForSet().members(LIKE_COLD_KEY);
        if (members == null || members.isEmpty()) {
            return Set.of();
        }
        List<Long> ids = new ArrayList<>(members.size());
        members.forEach(member -> ids.add(Long.valueOf(member)));
        return new java.util.LinkedHashSet<>(ids);
    }

    /** 对账修复：用真相值覆盖 Redis，并摘掉 cold 标记 */
    public void repair(Long contentId, int truth) {
        redisTemplate.opsForHash().put(LIKE_COUNT_KEY, String.valueOf(contentId), String.valueOf(truth));
        redisTemplate.opsForSet().remove(LIKE_COLD_KEY, String.valueOf(contentId));
    }

    /** 判重窗口清理：删除 score 落在 {@code [0, before]} 的记录 */
    public long purgeProcessed(long before) {
        Long removed = redisTemplate.opsForZSet()
                .removeRangeByScore(LIKE_PROCESSED_KEY, 0, before);
        return removed == null ? 0 : removed;
    }

    private void validate(LikeEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("点赞事件为空");
        }
        if (event.version() != LikeEvent.CURRENT_VERSION) {
            throw new IllegalArgumentException("不认识的事件版本：" + event.version());
        }
        if (event.eventId() <= 0 || event.contentId() <= 0 || event.userId() <= 0) {
            throw new IllegalArgumentException("事件 id 非法：" + event);
        }
        if (event.delta() != 1 && event.delta() != -1) {
            throw new IllegalArgumentException("delta 只能是 +1/-1：" + event.delta());
        }
        if (event.occurredAt() <= 0) {
            throw new IllegalArgumentException("occurredAt 必须为正：" + event.occurredAt());
        }
    }
}
