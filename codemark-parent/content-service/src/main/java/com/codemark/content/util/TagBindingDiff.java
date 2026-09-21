package com.codemark.content.util;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * 内容-标签绑定的差集计算：纯粹的集合运算，不碰任何数据库。
 *
 * <p>作为独立模块存在（而不是 ServiceImpl 的私有方法），是因为它有真实算法含量、
 * 且调用方和测试要穿过同一个接口：Service 的差集删除/插入逻辑与单元测试
 * 共用这几个静态入口，不存在「为测试单独开一扇包级后门」的两面。</p>
 */
public final class TagBindingDiff {

    private TagBindingDiff() {
    }

    /**
     * 待删除的绑定：旧的里有、新的里没有。
     */
    public static Set<Long> staleIds(Set<Long> existing, Set<Long> target) {
        return existing.stream().filter(id -> !target.contains(id)).collect(Collectors.toSet());
    }

    /**
     * 待新增的绑定：新的里有、旧的里没有。
     */
    public static Set<Long> missingIds(Set<Long> existing, Set<Long> target) {
        return target.stream().filter(id -> !existing.contains(id)).collect(Collectors.toSet());
    }
}
