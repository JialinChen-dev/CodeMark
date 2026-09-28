package com.codemark.content.service;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.content.vo.AuthorBriefVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 作者信息组装器 —— 两段式组装的「跨服务第二段」（Day13 决策 5）。
 *
 * <p>user_db 与 content_db 分库，SQL JOIN 不可行，作者信息只能走 Feign。
 * 这里有两条铁律：</p>
 * <ul>
 *   <li><b>必须批量</b>：一次请求只发一个 {@code getBriefs(ids)}，
 *       循环里逐个调就是把 N+1 从数据库层搬到网络层。</li>
 *   <li><b>必须降级</b>：user-service 抖动时列表不能打不开 ——
 *       拿不到就给占位昵称（{@link AuthorBriefVO#UNKNOWN_NICKNAME}）。
 *       一个旁路数据源挂掉，只损失它自己的字段，不损失主接口。
 *       去掉这个 try-catch，user-service 一挂整个列表 500。</li>
 * </ul>
 *
 * <p>查询路径无事务，所以这里的 Feign 不违反 Day12「事务内禁慢 IO」——
 * 那条红线管写路径。</p>
 */
@Slf4j
@Component
public class AuthorAssembler {

    private final UserFeignClient userFeignClient;

    public AuthorAssembler(UserFeignClient userFeignClient) {
        this.userFeignClient = userFeignClient;
    }

    /**
     * 批量取作者信息，任何缺失/失败都落到占位，保证 author 字段永远非 null。
     */
    public Map<Long, AuthorBriefVO> byIds(Collection<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        try {
            List<UserBriefVO> briefs = userFeignClient.getBriefs(List.copyOf(userIds)).getData();
            Map<Long, AuthorBriefVO> byId = briefs == null ? Map.of() : briefs.stream()
                    .collect(Collectors.toMap(UserBriefVO::getId, AuthorBriefVO::from, (a, b) -> a));
            // 查不到的用户（已注销/新注册未同步）也落占位，不让 author 出现 null
            userIds.forEach(id -> byId.putIfAbsent(id, AuthorBriefVO.unknown(id)));
            return byId;
        } catch (Exception e) {
            log.warn("作者信息降级：user-service 不可用({})，{} 个作者用占位昵称", e.getMessage(), userIds.size());
            return userIds.stream()
                    .collect(Collectors.toMap(Function.identity(), AuthorBriefVO::unknown));
        }
    }
}
