package com.codemark.interaction.service.impl;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 通知的触发者信息组装器（Day23）。
 * 与 {@code CommentAssembler} 同一套降级范式：批量 + 永不返回 null。
 */
@Slf4j
@Component
public class NotificationAssembler {

    /**
     * 系统通知的哨兵值：{@code actor_id = 0} 表示「没有触发者」。
     *
     * <p>
     * 与 DDL 的 DEFAULT 0 一致。参见 entity.Notification#actorId 的注释：
     * 唯一索引的列必须 NOT NULL，因为 MySQL 不认为两个 NULL 互为重复。
     * </p>
     */
    public static final long SENTINEL_ACTOR = 0L;

    private final UserFeignClient userFeignClient;

    public NotificationAssembler(UserFeignClient userFeignClient) {
        this.userFeignClient = userFeignClient;
    }

    /**
     * 批量取触发者信息。{@code sender} 查不到就是 {@code null}，
     * <b>不落占位昵称</b> —— 空对象会让前端渲染出空白方块。
     *
     * <p>
     * <b>本类与评论组装器有一处刻意的不同</b>：它<b>不能</b>把查询失败的
     * {@code actor_id} 也降级成"未知用户"。原因是<b>非对称降级</b>：
     * </p>
     * <ul>
     * <li>装饰性字段（昵称、头像）→ 可以降级，挂了只让头像变占位。</li>
     * <li>但 {@code actorId = 0}（系统通知）→ <b>不是降级，是业务事实</b>，
     * 它意味着"没有触发者"。必须原样保留，绝不能被当成一个 id 去查用户。</li>
     * </ul>
     * <p>
     * 所以取 id 的地方要先过滤掉 0：拿 0 去查 user-service 只会得到一个空结果，
     * 徒增一次无谓调用。
     * </p>
     */
    public Map<Long, UserBriefVO> byActorIds(Collection<Long> actorIds) {
        // 先过滤哨兵值：0 不是"用户 0"，它是"没有触发者"
        List<Long> real = actorIds.stream()
                .filter(java.util.Objects::nonNull)
                .filter(id -> id != SENTINEL_ACTOR)
                .distinct()
                .toList();
        if (real.isEmpty()) {
            // 全部是系统通知 —— 一次 Feign 都不该发
            return Map.of();
        }
        try {
            Result<List<UserBriefVO>> result = userFeignClient.getBriefs(real);
            List<UserBriefVO> briefs = result == null ? null : result.getData();
            return briefs == null ? Map.of()
                    : briefs.stream()
                            .collect(Collectors.toMap(UserBriefVO::getId, Function.identity(), (a, b) -> a));
        } catch (Exception e) {
            // 降级：触发者信息拿不到 → sender 为 null，通知列表照样能打开。
            // 这与「装饰性字段降级」一致，但绝不能反过来给个假昵称 ——
            // 假昵称会被当成真实用户显示在通知里。
            log.warn("通知触发者信息降级：user-service 不可用({})，{} 个触发者显示为空",
                    e.getMessage(), real.size());
            return Map.of();
        }
    }
}
