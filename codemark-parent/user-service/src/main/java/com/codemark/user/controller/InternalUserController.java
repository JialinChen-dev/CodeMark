package com.codemark.user.controller;

import com.codemark.common.auth.RoleSnapshot;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
import com.codemark.user.service.SysUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 内部接口：供网关做角色二次校验（第二层查库）。
 *
 * 为什么单独开一个内部接口：JWT 无状态，管理员降权 / 用户提权之后，
 * 旧 token 里的角色声明会滞后到过期为止。网关对 /api/admin/** 命中时
 * 通过服务发现直连本接口拿当前真实角色，权力变更即刻生效。
 *
 * 安全边界：网关只路由 /api/**，所以外部访问不到 /internal/**；
 * 部署时业务服务不映射宿主机端口（Day37），进一步保证只能内网直连。
 */
@Tag(name = "内部接口", description = "仅供网关通过服务发现调用，不经过网关路由")
@RestController
@RequestMapping("/internal/users")
public class InternalUserController {

    @Autowired
    private SysUserService sysUserService;

    @Operation(summary = "查询用户当前角色快照", description = "网关管理员路径二次校验的数据源")
    @GetMapping("/{userId}/roles")
    public Result<RoleSnapshot> roleSnapshot(@PathVariable("userId") Long userId) {
        return Result.success(sysUserService.getRoleSnapshot(userId));
    }

    /**
     * 批量用户简要信息（Day13 决策 5）：内容服务列表组装 author 的数据源。
     * 一次调用回一页所需的全部作者 —— 内容服务侧严禁在循环里逐个调本接口。
     */
    @Operation(summary = "批量查询用户简要信息", description = "只回 id/nickname/avatar，敏感列在 SQL 层裁掉")
    @GetMapping("/briefs")
    public Result<List<UserBriefVO>> briefs(@RequestParam("ids") List<Long> ids) {
        return Result.success(sysUserService.getBriefs(ids));
    }
}
