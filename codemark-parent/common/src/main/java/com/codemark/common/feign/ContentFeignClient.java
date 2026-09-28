package com.codemark.common.feign;

import com.codemark.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * content-service 的内部接口客户端（user-service 组装个人主页统计用）。
 *
 * <p>与 {@link UserFeignClient} 同一套约定：只声明契约，<b>不带 fallback</b>。
 * 降级策略放在调用方（Service）的 try-catch 里，不放注解 ——
 * 注解里的 fallback 会把「统计挂了返回 0」这个业务决策藏进框架配置，
 * 读代码的人看不见，改的时候也想不到。</p>
 */
@FeignClient(name = "content-service")
public interface ContentFeignClient {

    /**
     * 批量查用户的已发布内容统计（content-service {@code /internal/contents/stats}）。
     *
     * <p>单个用户也走批量接口：将来列表页要一次显示多个作者的统计时不用改契约，
     * 而且一次网络往返的成本和查一个人几乎一样。</p>
     */
    @GetMapping("/internal/contents/stats")
    Result<List<ContentStatsVO>> getStats(@RequestParam("userIds") List<Long> userIds);
}
