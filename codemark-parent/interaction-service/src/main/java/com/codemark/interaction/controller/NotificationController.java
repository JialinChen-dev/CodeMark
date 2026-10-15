package com.codemark.interaction.controller;

import com.codemark.common.notify.NotificationType;
import com.codemark.common.result.PageVO;
import com.codemark.common.result.Result;
import com.codemark.interaction.dto.NotificationVO;
import com.codemark.interaction.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 通知接口，契约见 {@code frontend/docs/api.md} 第 3.9–3.11。
 *
 * <p><b>类级不挂 {@code @RequestMapping} 短前缀，每个方法写全路径</b>。
 * 网关按 {@code Path=/api/interaction/**} 路由，服务内映射必须与契约一字不差，
 * 否则路由得到、映射不存在 → 404，还会被全局异常处理器吞成 500，极难排查
 * （api.md 0.2 点名的反模式，Day19/21/22 已犯三次）。</p>
 *
 * <p>本文件此前挂的是 {@code @RequestMapping("/notification")} ——
 * 网关不会去掉这个前缀，于是所有路径都对不上。</p>
 *
 * <p>触达方式：Day23 只做「拉」（前端主动查 3.9/3.10），不做推送。
 * 二期演进与理由见 api.md 7.1 —— 一句话版本：
 * <b>通知表是唯一真相，推送只是加速器，所以拉的那两个接口永不删除。</b></p>
 *
 * <p>三个接口<b>全部要求登录</b>（契约 3.11 第 1 条）：通知没有"公开可看"的中间状态。
 * {@code receiverId} <b>只从可信头取，绝不从查询参数取</b> ——
 * 后者等于任何人传 {@code ?receiverId=8} 就能读别人的通知。</p>
 */
@Tag(name = "通知", description = "3.9–3.11 通知列表 / 未读数 / 标记已读")
@RestController
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    /**
     * 3.9 通知列表。
     *
     * <p>⚠️ {@code isRead}/{@code type} 用 {@code String} 接而不是 {@code Integer}：
     * {@code ?isRead=}（空串）接成 Integer 会抛类型转换异常 → 400，
     * 而契约要求"空串等同未传"（3.11 第 3 条）。</p>
     *
     * <p>非法值按未传处理而不是 400：这个区别在界面上表现为"已读通知丢了"。</p>
     */
    @Operation(summary = "通知列表", description = "isRead/type 空串或非法值等同未传；sender 内联，系统通知为 null")
    @GetMapping("/api/interaction/notifications")
    public Result<PageVO<NotificationVO>> list(
            @RequestHeader("X-User-Id") Long userId,
            @RequestParam(value = "isRead", required = false) String isRead,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "page", required = false) Long page,
            @RequestParam(value = "size", required = false) Long size) {
        return Result.success(notificationService.list(
                userId, isReadOrNull(isRead), typeOrNull(type), page, size));
    }

    /**
     * 3.10 未读通知数（顶栏红点）。
     *
     * <p>响应是 {@code { "count": 3 }}，不是裸数字 —— 契约 0.3 要求所有响应带 code/data。</p>
     */
    @Operation(summary = "未读通知数", description = "顶栏红点用")
    @GetMapping("/api/interaction/notifications/unread-count")
    public Result<Map<String, Integer>> unreadCount(@RequestHeader("X-User-Id") Long userId) {
        return Result.success(Map.of("count", (int) notificationService.unreadCount(userId)));
    }

    /**
     * 3.11 标记单条已读。
     *
     * <p><b>幂等</b>：已读的再标一次返回 200 + 当前未读数，不返回 3007
     * （否则用户重复点击会看到报错，契约 3.11 第 4 条）。</p>
     *
     * <p>返回 {@code { unreadCount }} 而不是空体：前端要靠它校准红点，
     * 不做本地 {@code -1}（3.11 第 5 条）。</p>
     */
    @Operation(summary = "标记单条已读", description = "幂等；返回操作后的未读数供前端校准红点")
    @PutMapping("/api/interaction/notifications/{notificationId}/read")
    public Result<Map<String, Integer>> markRead(@RequestHeader("X-User-Id") Long userId,
                                                 @PathVariable("notificationId") Long notificationId) {
        return Result.success(Map.of("unreadCount", notificationService.markRead(userId, notificationId)));
    }

    /** 3.11 全部已读，同样幂等。 */
    @Operation(summary = "全部已读", description = "幂等；返回操作后的未读数（恒为 0）")
    @PutMapping("/api/interaction/notifications/read-all")
    public Result<Map<String, Integer>> markAllRead(@RequestHeader("X-User-Id") Long userId) {
        return Result.success(Map.of("unreadCount", notificationService.markAllRead(userId)));
    }

    /**
     * 空串/非法值 → null（当未传）。
     *
    /**
     * {@code isRead} 查询参数 → 可用值，非法值<b>当未传</b>。
     *
     * <h3>⚠️ 这里绝对不能兜底成 0</h3>
     * <p>{@code isRead=}（空串）如果被解析成 0，查询就变成「只查未读」，
     * 用户会看到「已读通知全没了」—— 而契约 3.11 的原意是「不筛」。
     * 这是本项目被点名过的坑。</p>
     *
     * <p>所以空串与非法值一律返回 {@code null}（不筛），0 与 1 才原样通过。</p>
     */
    private static Integer isReadOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return (v == 0 || v == 1) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * {@code type} 查询参数 → 可用值，非法值<b>当未传</b>。
     *
     * <h3>⚠️ 这里曾经把合法值写成 {@code case 0,1,2,3}，而 Day24 加了 {@code REVIEW = 4}</h3>
     * <p>后果是静默的：用户点「审核通知」标签传 {@code type=4}，
     * 落到 {@code default -> null} → <b>变成「不筛选」</b>，
     * 于是看到全部通知而不是审核通知。界面像坏了，但没有报错。</p>
     *
     * <h3>为什么它<b>没被任何既有测试抓到</b></h3>
     * <p>因为白名单型校验与「新增枚举值」天然冲突：
     * 当所有筛选测试用的都是 {@code type=1} 时，
     * {@code REVIEW=4} 的加入<b>不会让任何一个既有测试变红</b>。</p>
     *
     * <p>修法不是「把 4 也加进 case」—— 下次加 5 时同样的坑会再踩一次。
     * 而是把判定交给 {@link NotificationType#isKnown(Integer)}，
     * 让「什么是合法 type」只有一份定义。新增类型只需要改那个类。</p>
     *
     * <p>⚠️ 这个方法<b>刻意不接受 0</b>，而 {@link #isReadOrNull} 接受：
     * 两者的合法取值集合不同（0/1 vs 1–4），
     * 共用一个解析方法就是让其中一个悄悄多出一个非法值 ——
     * 那正是当初这个 bug 的形态。</p>
     */
    private static Integer typeOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int v = Integer.parseInt(raw.trim());
            return NotificationType.isKnown(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
