package com.codemark.content.cache;

/**
 * 缓存查询三态：HIT 命中正常值 / EMPTY 命中空值标记 / MISS 未缓存。
 * 业务层必须区分 EMPTY 与 MISS，否则空值缓存等于没做。
 */
public record CacheLookup<T>(Status status, T value) {

    public enum Status {
        HIT, EMPTY, MISS
    }

    public static <T> CacheLookup<T> hit(T value) {
        return new CacheLookup<>(Status.HIT, value);
    }

    public static <T> CacheLookup<T> empty() {
        return new CacheLookup<>(Status.EMPTY, null);
    }

    public static <T> CacheLookup<T> miss() {
        return new CacheLookup<>(Status.MISS, null);
    }

    public boolean isHit() {
        return status == Status.HIT;
    }

    public boolean isEmpty() {
        return status == Status.EMPTY;
    }

    public boolean isMiss() {
        return status == Status.MISS;
    }
}
