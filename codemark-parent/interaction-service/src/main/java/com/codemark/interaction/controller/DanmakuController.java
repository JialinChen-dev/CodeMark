package com.codemark.interaction.controller;

import com.codemark.common.result.Result;
import com.codemark.common.utils.UserContextHolder;
import com.codemark.interaction.dto.DanmakuCreateDTO;
import com.codemark.interaction.dto.DanmakuVO;
import com.codemark.interaction.service.DanmakuService;
import com.codemark.interaction.ws.DanmakuBroadcaster;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * 弹幕接口，契约见 {@code frontend/docs/api.md} 3.6 / 3.7。
 *
 * <p>类级不挂 {@code @RequestMapping} 短前缀 —— 脚手架生成的 {@code /danmaku}
 * 网关路由不到（网关只映射 {@code /api/**}）。</p>
 *
 * <p>历史弹幕列表在 {@code PublicPaths} 里是白名单（只读公开，契约 0.4）：
 * 看弹幕不需要登录。发送则要求登录—— 拦截器拦的是 {@code POST}，
 * 匿名发弹幕会得到 401（契约 3.7 明写「禁止匿名发弹幕」）。</p>
 */
@Tag(name = "弹幕", description = "历史弹幕查询 / 发送弹幕")
@RestController
public class DanmakuController {

    private final DanmakuService danmakuService;
    private final DanmakuBroadcaster broadcaster;

    public DanmakuController(DanmakuService danmakuService, DanmakuBroadcaster broadcaster) {
        this.danmakuService = danmakuService;
        this.broadcaster = broadcaster;
    }

    /**
     * 3.6 历史弹幕（公开）。
     *
     * <p>start / end 缺省时交给 Service 兜底（0 / 不限）。
     * ⚠️ Day35-A 起 Service 会把窗口夹到 {@code codemark.danmaku.history.max-window-seconds}
     * 以内（默认 60 秒）—— 截断不报错，与契约 3.6.1「end 超长按实际数据返回」同一口径。</p>
     */
    @Operation(summary = "历史弹幕", description = "闭区间 [start, end]；start 默认 0，end 默认不限")
    @GetMapping("/api/interaction/danmaku")
    public Result<List<DanmakuVO>> list(@RequestParam("contentId") Long contentId,
                                       @RequestParam(value = "start", required = false) BigDecimal start,
                                       @RequestParam(value = "end", required = false) BigDecimal end) {
        return Result.success(danmakuService.listByRange(contentId, start, end));
    }

    /**
     * Day35-D 增量拉取：只取游标之后的新弹幕。
     *
     * <p>与 {@link #list} 并存而不是替换：区间查询是「拖到第 N 秒要看到第 N 秒的弹幕」，
     * 必须能随机定位；增量是「已经在看了，只想知道新来了什么」，只能向前。
     * 两种访问模式掺在一个接口里会让缓存、索引、分页语义都变得说不清。</p>
     *
     * <p>单页不返回总数、也不接受页码 —— 游标分页的代价就写在这里，
     * 调用方用最后一条的 playTime/id 续拉。</p>
     */
    @Operation(summary = "增量弹幕", description = "游标 (since, sinceId) 之后、按 play_time 升序，最多 limit 条")
    @GetMapping("/api/interaction/danmaku/since")
    public Result<List<DanmakuVO>> listSince(@RequestParam("contentId") Long contentId,
                                            @RequestParam(value = "since", required = false) BigDecimal since,
                                            @RequestParam(value = "sinceId", required = false) Long sinceId,
                                            @RequestParam(value = "limit", required = false) Integer limit) {
        return Result.success(danmakuService.listSince(contentId, since, sinceId, limit));
    }

    /**
     * 3.7 发送弹幕（需登录）。
     *
     * <p>userId 从会话取，不接受请求体传入 —— 否则任何人都能以别人名义发弹幕。</p>
     */
    @Operation(summary = "发送弹幕", description = "同步落库；Day32 会改成 Kafka 异步")
    @PostMapping("/api/interaction/danmaku")
    public Result<DanmakuVO> send(@Valid @RequestBody DanmakuCreateDTO dto) {
        DanmakuVO saved = danmakuService.send(UserContextHolder.getUserId(), dto);
        // HTTP 入口同样广播：前端发送走 REST（错误码/频控契约完整），
        // 订阅者要能立刻看到别人的弹幕，不能只落库。
        broadcaster.broadcast(saved);
        return Result.success(saved);
    }
}