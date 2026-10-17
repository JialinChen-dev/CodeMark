package com.codemark.interaction.service.impl;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 评论的跨服务信息组装器（Day22 第二段组装）。
 * user_db 与 interaction_db 分库，SQL JOIN 不可行，用户信息只能走 Feign。
 */
@Slf4j
@Component
public class CommentAssembler {

    private final UserFeignClient userFeignClient;

    public CommentAssembler(UserFeignClient userFeignClient) {
        this.userFeignClient = userFeignClient;
    }

    /**
     * 批量取用户信息，任何缺失/失败都落到占位，保证 user 字段永远非 null。
     *
     * 两条铁律与 content-service 的 {@code AuthorAssembler} 完全一致：
     * <li><b>必须批量</b>：一次 {@code getBriefs(ids)} 覆盖本页所有评论者
     * + 所有被回复者。循环里逐个调就是把 N+1 从数据库层搬到网络层。</li>
     * <li><b>必须降级</b>：user-service 抖动时评论区不能打不开 ——
     * 拿不到就给占位昵称。一个旁路数据源挂掉只损失它自己的字段。</li>
     * 
     * 为什么降级是「非对称」的：{@code replies}、{@code replyCount} 是
     * interaction_db 自己的数据，绝不降级；只有 {@code user.nickname} 这个
     * 来自别的库、拿不到也不影响主功能的字段才降级。
     * 注意入参要先<b>去重</b>：本页 10 条评论可能有 3 个相同的作者，
     * 不去重就是拿同一个 id 查 3 次 —— 虽然 Feign 会自己处理，
     * 但 URL 里重复的 id 串会白白撑长请求。
     *
     * 🔴 返回值的不变量：{@code nickname} 永远非空白</h3>
     * <p>
     * 本类曾只对「查不到的用户」兜底（{@code putIfAbsent}），
     * 于是留下一个洞：<b>用户查得到、但它的 nickname 是 null</b>。
     * 库里真有这种行（早期注册的 test / test2 / day10chk90177 / test4 没填昵称）。
     * 症状是：这条回复的 {@code replyUserNickname} 为 null，
     * 前端 {@code v-if="comment.replyUserNickname"} 判假 →
     * <b>「回复 @某人」的箭头整块消失</b>，而这条明明回复了人。
     * </p>
     * <p>
     * 更糟的是它<b>只影响一部分回复</b>：回复昵称正常的人时箭头在，
     * 回复这几个无名账号时箭头不在 —— 看上去像随机 bug。
     * </p>
     * <p>
     * <b>为什么不能指望 user-service 兜底</b>：它确实有 {@code resolveNickname}，
     * 但消费端不能把「对端一定守约定」当成前提 ——
     * 对端降级、灰度发布、前后端分批上线，任何一个都会让 null 穿过来。
     * <b>跨服务边界的字段，消费端必须自己再守一次。</b>
     * </p>
     */
    public Map<Long, UserBriefVO> byIds(Collection<Long> userIds) {
        List<Long> distinct = userIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        try {
            Result<List<UserBriefVO>> result = userFeignClient.getBriefs(distinct);
            List<UserBriefVO> briefs = result == null ? null : result.getData();
            // withNickname 在这里逐条补齐 —— 它是「nickname 必非空白」这条不变量的
            // 唯一执行点。加在 byId 而不是 toVO 里，是因为 user 与 replyUserNickname
            // 两个字段都从这张 map 出，在出口守住一次就够，不会漏掉第二个调用点。
            Map<Long, UserBriefVO> byId = briefs == null ? new LinkedHashMap<>()
                    : briefs.stream()
                            .filter(b -> b != null && b.getId() != null)
                            .collect(Collectors.toMap(UserBriefVO::getId,
                                    CommentAssembler::withNickname, (a, b) -> a, LinkedHashMap::new));
            // 查不到的用户（已注销 / 新注册未同步）也落占位，不让 user 变成 null
            for (Long id : distinct) {
                byId.putIfAbsent(id, unknown(id));
            }
            return byId;
        } catch (Exception e) {
            log.warn("评论用户信息降级：user-service 不可用({})，{} 个用户用占位昵称",
                    e.getMessage(), distinct.size());
            Map<Long, UserBriefVO> fallback = new LinkedHashMap<>();
            distinct.forEach(id -> fallback.put(id, unknown(id)));
            return fallback;
        }
    }

    /**
     * 补齐昵称：空/空白时用「用户 + id」。
     *
     * <p>
     * 直接改这个 VO 并返回 —— 它是 Feign 刚反序列化出来的临时对象，
     * 本方法之外没人持有它，不存在「改到别人共享的状态」的问题；
     * 复制一个新对象反而会让人以为原对象不能动。
     * </p>
     *
     * <p>
     * ⚠️ 判空白用 {@code isBlank} 而不是只判 null：「兜 null 不兜空串」
     * 是最常见的半吊子修法，库里换个方式写进去就又崩一次。
     * </p>
     *
     * <p>
     * 兜底文案带 id 是为了区分「多个无名账号」——
     * 写死「未知用户」会让它们在评论区看起来像同一个人。
     * </p>
     */
    private static UserBriefVO withNickname(UserBriefVO vo) {
        if (vo.getNickname() == null || vo.getNickname().isBlank()) {
            vo.setNickname("用户" + vo.getId());
        }
        return vo;
    }

    /** 占位用户：字段齐全，昵称标明是占位，绝不用 null 或空串。 */
    private static UserBriefVO unknown(Long id) {
        UserBriefVO vo = new UserBriefVO();
        vo.setId(id);
        vo.setNickname("用户" + id);
        vo.setAvatar(null);
        return vo;
    }
}
