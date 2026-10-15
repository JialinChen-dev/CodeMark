package com.codemark.content.service;

import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 点赞状态组装器 —— 详情接口 {@code liked} 字段的跨服务来源（api.md 2.3）。
 *
 * <h3>降级方向：它挂了只该让按钮不高亮</h3>
 * <p>用户点进详情页<b>必须能看见内容</b>，点赞态只是那颗按钮亮不亮。
 * interaction-service 挂掉时返回「没点赞」，代价是用户以为没点过（多点一次，
 * 而点赞接口本身幂等，不会多计数）；反过来抛异常，代价是整个详情页打不开 ——
 * 拿一个主功能换一个旁路字段，方向反了。</p>
 *
 * <p>所以降级策略是<b>非对称</b>的：{@code liked}（装饰性）降级，
 * {@code likeCount}（内容本身）绝不降级 —— 后者是 content 表自己的列，
 * 不经过这次 Feign。</p>
 *
 * <h3>为什么作者信息之后又多一个旁路来源</h3>
 * <p>{@link AuthorAssembler} 管「作者昵称拿不到给占位」，本类管「点赞态拿不到给 false」，
 * 是同一个道理：跨库读只能走 Feign，而 Feign 会失败。两条铁律也相同 ——
 * <b>必须批量</b>（绝不循环逐个调）、<b>必须降级</b>（异常不外抛）。</p>
 */
@Slf4j
@Component
public class LikeStatusAssembler {

    private final InteractionFeignClient interactionFeignClient;

    public LikeStatusAssembler(InteractionFeignClient interactionFeignClient) {
        this.interactionFeignClient = interactionFeignClient;
    }

    /**
     * 批量取已点赞的 contentId 集合，任何失败都退化成空集合。
     *
     * <p>返回空集合 = 「都没点过」= 按钮不高亮，正是决策①要的降级方向。</p>
     *
     * <p>调用方<b>不需要</b>再判空：本方法永不返回 null。</p>
     */
    public Set<Long> likedIds(Long userId, Collection<Long> contentIds) {
        // 未登录短路：没有用户就没有「我点过什么」这回事，为它发一次网络往返是纯浪费。
        // 放在这里而不是 Controller，是因为「匿名也给 false」是业务口径，Service 层说更清楚。
        if (userId == null || contentIds.isEmpty()) {
            return Set.of();
        }
        try {
            Result<List<Long>> result = interactionFeignClient.listLikedContentIds(userId, List.copyOf(contentIds));
            // 服务间调用不会抛异常，只会把失败装进 Result —— 只 catch 异常会漏掉这一半
            if (result == null || !result.isSuccess() || result.getData() == null) {
                log.warn("点赞态降级：interaction-service 返回失败 code={}，按未点赞渲染", 
                        result == null ? "null" : result.getCode());
                return Set.of();
            }
            return Set.copyOf(result.getData());
        } catch (Exception e) {
            // 不外抛：详情页只损失 liked 字段，不损失整个页面（同 AuthorAssembler 的取舍）
            log.warn("点赞态降级：interaction-service 不可用({})，{} 条内容按未点赞渲染",
                    e.getMessage(), contentIds.size());
            return Set.of();
        }
    }

    /**
     * 单条判定的便捷入口。详情页现在只有一条，将来列表页会换成批量版本，
     * 但「降级方向」这条规则两边必须一致，所以都从这里出。
     */
    public boolean isLiked(Long userId, Long contentId) {
        return likedIds(userId, Set.of(contentId)).contains(contentId);
    }
}