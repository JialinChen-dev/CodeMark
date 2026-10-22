package com.codemark.interaction.service.impl;

import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;

import java.util.List;

/**
 * {@link DanmakuCounter} 的 Redis 实现：INCR 与 PEXPIRE 在一次 Lua 里跑完，
 * 服务端执行不可被打断（手写两条命令会留下永不过期的 key → 该用户被永久限流）。
 */
public class RedissonDanmakuCounter implements DanmakuCounter {

    /** INCR 只在计数为 1 时设 TTL：窗口起点固定在第一次发送，而不是每次发送都往后推 */
    private static final String INCR_WITH_TTL = """
            local count = redis.call('incr', KEYS[1])
            if count == 1 then
              redis.call('pexpire', KEYS[1], ARGV[1])
            end
            return count
            """;

    private final RedissonClient redissonClient;

    public RedissonDanmakuCounter(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    /**
     * ⚠️ 每次都要显式给 {@link StringCodec}：Redisson 默认编解码器会把 key 编成二进制，
     * 于是 redis-cli 里看不到 codemark:limit:danmaku:*，运维排查等于瞎摸。
     * Redis 异常一律包装成 {@link UnavailableException}，由限流器决定降级方向。
     */
    @Override
    public long incrementAndGet(String key, long windowMillis) {
        try {
            Long count = redissonClient.getScript(StringCodec.INSTANCE)
                    .eval(RScript.Mode.READ_WRITE, INCR_WITH_TTL, RScript.ReturnType.INTEGER,
                            List.<Object>of(key), windowMillis);
            return count == null ? 0L : count;
        } catch (RedisException backendDown) {
            throw new UnavailableException("弹幕限流计数不可用", backendDown);
        }
    }

    @Override
    public long get(String key) {
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            String raw = bucket.get();
            return raw == null ? 0L : Long.parseLong(raw);
        } catch (RedisException backendDown) {
            throw new UnavailableException("弹幕限流计数不可用", backendDown);
        }
    }
}
