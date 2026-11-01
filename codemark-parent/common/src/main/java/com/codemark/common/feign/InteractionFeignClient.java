package com.codemark.common.feign;

import com.codemark.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * interaction-service 的内部接口客户端（content-service 填详情 {@code liked} 用）。
 *
 * <p>方向与 {@link ContentFeignClient} 相反：Day21 是 interaction 改 content 的计数，
 * 这次是 content 反过来读 interaction 的点赞行。<b>只读</b>，不构成写循环 ——
 * 写路径单向（interaction → content），读路径反着来，两者不会互相等待。</p>
 *
 * <p>同样<b>不带 fallback</b>：降级决策（「按钮不高亮」）写在
 * {@code LikeStatusAssembler} 的 try-catch 里，因为那是业务决策，
 * 藏进注解就看不见了。</p>
 */
@FeignClient(name = "interaction-service")
public interface InteractionFeignClient {

    /**
     * 批量查「这些内容里哪些已被该用户点赞」（interaction-service {@code /internal/likes/liked-content-ids}）。
     *
     * <p>返回<b>已点赞的子集</b>而不是逐个布尔：调用方要的是「id 在不在集合里」，
     * 让被调方只回命中项，响应体大小与总内容数无关，只与命中数有关。</p>
     *
     * <p>为什么必须批量：详情页现在只查 1 条，但列表页将来要一次显示 20 张卡片的
     * 点赞态。签名先按批量定，调用方传单元素列表 —— 契约不用为了「现在只有 1 个」
     * 而设计成逐条查，那是把 N+1 从数据库层搬到网络层的标准做法。</p>
     */
    @GetMapping("/internal/likes/liked-content-ids")
    Result<List<Long>> listLikedContentIds(@RequestParam("userId") Long userId,
                                            @RequestParam("contentIds") List<Long> contentIds);

    /**
     * 创建一条通知（Day23/24）。被调方是 {@code InternalNotificationController}。
     *
     * <h3>⚠️ {@code actorId} 是「操作人」，不能传 receiver 自己</h3>
     * <p>interaction-service 有一条铁律：{@code receiverId.equals(actorId)} 时
     * 直接 return（自己操作自己不通知）。
     * 所以审核通知的 actorId 必须是<b>管理员</b>而不是作者 ——
     * 填错的话 receiver 与 actor 都是作者，通知被<b>静默丢弃</b>，
     * 而且不打任何日志（那是一条正常的 early return）。
     * 作者会永远不知道自己过了还是被驳回。</p>
     *
     * <p>actorId 的第二个作用是参与通知唯一索引
     * {@code (receiver_id, type, related_id, actor_id)}：
     * 同一个管理员重复审核同一条内容只留一条通知（幂等），
     * 换一个管理员则各有一条（该让两个人都知道）。</p>
     *
     * <p>同样<b>不带 fallback</b>：审核结果不因为一条通知发不出去而失败
     * （状态已经提交，回滚不了），这条决策写在调用方的 try-catch 里。</p>
     */
    @PostMapping("/internal/notifications")
    Result<Long> createNotification(@RequestParam("receiverId") Long receiverId,
                                    @RequestParam("relatedId") Long relatedId,
                                    @RequestParam("type") Integer type,
                                    @RequestParam("content") String content,
                                    @RequestParam("actorId") Long actorId);

    /**
     * 点赞真值（Day33 对账用）：按 contentId 批量 COUNT。
     *
     * <p>⚠️ 每个入参都必须返回一项（无点赞行的返回 0）。调用方只信「完整列表」，
     * 不信「缺失 key」—— 缺失说明对端不完整，那一轮就不能拿它当真相。</p>
     */
    @GetMapping("/internal/likes/counts")
    Result<java.util.List<ContentIdCountVO>> countLikes(@RequestParam("contentIds") java.util.List<Long> contentIds);

    /**
     * 评论真值（Day33 通道 C 对账用）：按 contentId 批量 COUNT <b>根评论</b>。
     *
     * <p>口径与 {@code countRoots} / {@code sync_counts.py} / 契约 3.3 一致：
     * 只数 {@code parent_id = 0 AND status = 0}。回复不计入。</p>
     */
    @GetMapping("/internal/comments/counts")
    Result<java.util.List<ContentIdCountVO>> countComments(
            @RequestParam("contentIds") java.util.List<Long> contentIds);
}