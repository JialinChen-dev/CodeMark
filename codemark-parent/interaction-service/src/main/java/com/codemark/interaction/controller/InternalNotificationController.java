package com.codemark.interaction.controller;

import com.codemark.common.result.Result;
import com.codemark.interaction.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 内部接口：<b>创建通知</b>（api.md 3.9 的写侧）。
 * 与 {@code InternalInteractionController} 分开挂是因为通知的触发者跨服务
 * （content-service 的审核、将来的其他域），放进 {@code Likes} 那个类里会让类名与职责不符。
 */
@Tag(name = "内部接口-通知", description = "仅供其他微服务通过服务发现调用，不经过网关路由")
@RestController
@RequestMapping("/internal/notifications")
public class InternalNotificationController {

    private final NotificationService notificationService;

    public InternalNotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    /**
     * 创建一条通知。
     *
     * <h3>🔴 这个 Controller 是 Spec 轴 review 抓出来的 P0</h3>
     * <p>
     * {@code InteractionFeignClient.createNotification} 从 Day24 就声明好了，
     * 而被调方<b>不存在</b>。于是每一条审核通知都发不出去，
     * 作者永远不知道自己过了还是被驳回。
     * </p>
     *
     * <p>
     * <b>它为什么一路全绿</b>：
     * </p>
     * <ul>
     * <li>调用方 {@code ContentReviewServiceImpl.notifyAuthor} catch 住所有异常只 warn
     * （这个决定<b>对的</b>：状态已提交，回滚不了也不该让管理员看到 500）；</li>
     * <li>所以 404 被静默吞掉，日志里只有一行没人看的 warn；</li>
     * <li>而 content-service 的单测全部 {@code @MockBean} 掉 FeignClient ——
     * mock 的东西根本不发请求，404 永远不会发生。</li>
     * </ul>
     *
     * <p>
     * <b>可复用的判据</b>：跨服务调用被 mock + 调用侧 fail-open 的 try-catch
     * = 「被调方端点存不存在」<b>没有任何测试会验</b>。
     * </p>
     *
     * <h3>为什么用 POST + 查询参数而不是请求体</h3>
     * <p>
     * 五个字段全是标量、没有嵌套结构，而接收端<b>不需要任何校验</b>
     * （唯一的过滤规则「自己操作自己不通知」在 Service 里）。
     * 建一个只装五个标量的 DTO 会让「哪些字段必填」这件事从<b>类型</b>
     * 退化成「文档里的一句话」。
     * </p>
     *
     * <h3>⚠️ {@code actorId} 是「操作人」，不能由调用方传 receiver 自己</h3>
     * <p>
     * Service 里有一条铁律：{@code receiverId.equals(actorId)} 时直接 return
     * （自己操作自己不通知）。而审核场景下这是最隐蔽的坑：
     * 调用方如果把 actorId 填成内容作者，receiver 与 actor 都是作者 →
     * <b>通知被静默丢弃且不打日志</b>。
     * </p>
     *
     * <p>
     * actorId 的第二个作用是参与唯一索引
     * {@code (receiver_id, type, related_id, actor_id)}：
     * 同一个管理员重复审核同一条内容只留一条（幂等），
     * 换一个管理员则各有一条（该让两个人都知道）。
     * </p>
     *
     * @return 新通知的 id；<b>重复时返回 0</b>而不是报 409
     */
    @Operation(summary = "创建通知", description = "幂等：四列 (receiver_id, type, related_id, actor_id) 重复时不报错；"
            + "actorId 是操作人不是 receiver")
    @PostMapping
    public Result<Long> create(
            @RequestParam("receiverId") Long receiverId,
            @RequestParam("relatedId") Long relatedId,
            @RequestParam("type") Integer type,
            @RequestParam("content") String content,
            @RequestParam("actorId") Long actorId) {
        return Result.success(notificationService.notify(receiverId, actorId, type, relatedId, content));
    }
}
