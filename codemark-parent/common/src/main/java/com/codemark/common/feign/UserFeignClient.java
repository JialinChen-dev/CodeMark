package com.codemark.common.feign;

import com.codemark.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "user-service")
public interface UserFeignClient {
    @GetMapping("/sys-user/api/user/nickname/{user_id}")
    Result<String> getNickName(@PathVariable("user_id") Long user_id);

    /**
     * 批量查用户简要信息（user-service /internal/users/briefs）。
     *
     * <p>列表页组装 author 必须走<b>一次批量调用</b>，绝不在循环里逐个调 ——
     * 那是把 N+1 从数据库层搬到网络层。调用方（AuthorAssembler）负责超时与降级：
     * 这里只声明契约，不带 fallback，避免把降级策略藏进注解里。</p>
     */
    @GetMapping("/internal/users/briefs")
    Result<List<UserBriefVO>> getBriefs(@RequestParam("ids") List<Long> ids);
}
