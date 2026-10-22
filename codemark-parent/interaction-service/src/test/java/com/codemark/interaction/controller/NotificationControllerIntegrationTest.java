package com.codemark.interaction.controller;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.notify.NotificationType;
import com.codemark.common.result.Result;
import com.codemark.interaction.entity.Notification;
import com.codemark.interaction.service.NotificationService;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 3.9–3.11 的 HTTP 边界测试（Day23）。
 *
 * <p>Seam：HTTP 接口 + 真实 Service + H2 真表。唯一替身是 user-service（不在本进程）。</p>
 *
 * <h3>这层专门验两件 Service 单测验不到的事</h3>
 * <ul>
 *   <li><b>唯一索引在真库里真的存在</b>。mock 掉 mapper 时 insert 从不执行，
 *       索引建没建、NULL 会不会漏，测试<b>一点线索都没有</b>。</li>
 *   <li><b>receiverId 只来自可信头</b>。Service 单测是直接传 userId 的，
 *       证明不了「用户能不能传别人的 receiverId 来读别人的通知」。</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class NotificationControllerIntegrationTest {

    private static final long RECEIVER = 7L;
    private static final long ACTOR = 8L;
    private static final long OTHER = 9L;
    private static final long CONTENT_ID = 800L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private NotificationService notificationService;

    @MockBean
    private UserFeignClient userFeignClient;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Notification.class);
    }

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM notification");
        jdbcTemplate.update("DELETE FROM content_comment");
    }

    /** 造一条真实评论：文案摘要取自 content_comment，所以两条评论必须文字不同，判重才只压在索引上 */
    private void givenComment(long commentId, String text) {
        jdbcTemplate.update("INSERT INTO content_comment "
                        + "(id, content_id, user_id, parent_id, content, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, 0, ?, 0, '2026-10-19 10:00:00', '2026-10-19 10:00:00')",
                commentId, CONTENT_ID, ACTOR, text);
    }

    private void insertNotification(long id, long receiverId, int type, long relatedId, long actorId) {
        jdbcTemplate.update("INSERT INTO notification "
                        + "(id, receiver_id, type, content, related_id, actor_id, is_read, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 0, '2026-10-08 10:00:00', '2026-10-08 10:00:00')",
                id, receiverId, type, "通知文案", relatedId, actorId);
    }

    private static UserBriefVO brief(long id, String nickname) {
        UserBriefVO v = new UserBriefVO();
        v.setId(id);
        v.setNickname(nickname);
        return v;
    }

    private RequestPostProcessor trustedUser(long userId) {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(userId));
            return request;
        };
    }

    // ==================================================================
    // 幂等：真库验唯一索引
    // ==================================================================

    @Test
    @DisplayName("同一个人对同一条内容发两次点赞通知 → 真库只留一行")
    void uniqueIndexBlocksDuplicateInRealDatabase() {
        notificationService.notifyLike(RECEIVER, ACTOR, CONTENT_ID);
        // 第二次必须被唯一索引挡住（内部 catch 掉，不外抛）
        notificationService.notifyLike(RECEIVER, ACTOR, CONTENT_ID);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Integer.class, RECEIVER);
        // ↓ mock 掉 mapper 时这条测试不可能失败 —— 它就是用来验 DDL 的
        assertThat(count).as("uk_receiver_type_biz_actor 必须真的生效").isEqualTo(1);
    }

    /**
     * 业务要求：同一个人对同一条内容的<b>不同评论</b>，被回复者要各收到一条通知。
     *
     * <p>必须用真库验：唯一索引缺 biz_sub_id 那一列时，两条不同评论会撞同一把键，
     * 第二条被 1062 吞掉 —— 而应用层的前置判重（文案不同）是<b>放行</b>的。
     * 两层口径不一致，通知就静默丢了，且日志里只有一行 debug。</p>
     */
    @Test
    @DisplayName("同一个人对同一条内容的两条不同评论 → 各收一条")
    void differentCommentsOnSameContentEachGetOne() {
        givenComment(901L, "第一条评论");
        givenComment(902L, "第二条评论");

        notificationService.notifyComment(RECEIVER, ACTOR, CONTENT_ID, 901L);
        notificationService.notifyComment(RECEIVER, ACTOR, CONTENT_ID, 902L);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Integer.class, RECEIVER);
        // 缺 biz_sub_id 时这里会停在 1
        assertThat(count).as("不同评论是不同的真实事件，不能被内容级的去重压掉").isEqualTo(2);
    }

    @Test
    @DisplayName("同一条评论被重复通知 → 仍然只有一条")
    void sameCommentNotifiesOnlyOnce() {
        givenComment(901L, "第一条评论");

        notificationService.notifyComment(RECEIVER, ACTOR, CONTENT_ID, 901L);
        notificationService.notifyComment(RECEIVER, ACTOR, CONTENT_ID, 901L);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Integer.class, RECEIVER);
        assertThat(count).as("放宽到评论粒度，不等于同一条评论可以重复通知").isEqualTo(1);
    }

    @Test
    @DisplayName("不同触发者点赞同一内容 → 各收一条（这就是 actorId 必须进唯一键的理由）")
    void differentActorsEachGetOne() {
        notificationService.notifyLike(RECEIVER, ACTOR, CONTENT_ID);
        notificationService.notifyLike(RECEIVER, OTHER, CONTENT_ID);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Integer.class, RECEIVER);
        // 少 actor_id 的话这里会停在 1 —— "先点赞的收不到后来人的通知"
        assertThat(count).isEqualTo(2);
    }

    @Test
    @DisplayName("系统通知落 0 哨兵值，且两条同内容通知只留一条")
    void systemNotificationSentinelDeduplicates() {
        notificationService.notifySystem(RECEIVER, "系统维护");
        notificationService.notifySystem(RECEIVER, "系统维护");

        Long actorId = jdbcTemplate.queryForObject("SELECT actor_id FROM notification", Long.class);
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification", Integer.class);
        assertThat(actorId).as("必须是 0 不是 null").isZero();
        // 若 actor_id 是 NULL，MySQL 唯一索引认为两行不重复 → 这里会是 2
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("自己操作自己 → 真库里没有行")
    void selfActionWritesNothingToRealDatabase() {
        notificationService.notifyLike(RECEIVER, RECEIVER, CONTENT_ID);

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notification", Integer.class);
        assertThat(count).isZero();
    }

    // ==================================================================
    // 路径与登录态
    // ==================================================================

    @Test
    @DisplayName("契约 3.9：GET /api/interaction/notifications 返回 200（旧前缀 /notification 必须 404）")
    void listUsesExactContractPath() throws Exception {
        mockMvc.perform(get("/api/interaction/notifications").with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 类级 @RequestMapping 曾挂在 /notification 上，这个请求必须 404
        mockMvc.perform(get("/notification").with(trustedUser(RECEIVER)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("未登录读通知 → 401")
    void anonymousCannotReadNotifications() throws Exception {
        mockMvc.perform(get("/api/interaction/notifications"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("传 receiverId 查询参数也读不到别人的通知（只认可信头）")
    void cannotReadOthersNotificationsByQueryParam() throws Exception {
        insertNotification(1L, OTHER, 1, CONTENT_ID, ACTOR);

        // receiverId 走查询参数时被完全忽略 —— 结果是当前用户（RECEIVER）自己的列表，空
        mockMvc.perform(get("/api/interaction/notifications")
                        .param("receiverId", String.valueOf(OTHER))
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records.length()").value(0));
    }

    // ==================================================================
    // 筛选语义
    // ==================================================================

    /**
     * 🔴 Standards 轴 review 抓到的真 bug：{@code intOrNull} 里的 switch 写的是
     * {@code case 0, 1, 2, 3}，而 Day24 给通知加了 {@code REVIEW = 4}。
     *
     * <p>后果是静默的：用户点「审核通知」标签传 {@code type=4}，
     * 落到 {@code default -> null} → <b>变成「不筛选」</b>，
     * 于是他看到的是<b>全部</b>通知而不是审核通知。
     * 界面上「审核」这个筛选器看起来是坏的，但没有任何报错。</p>
     *
     * <p>更值得记的是它<b>为什么没被现有测试抓到</b>：
     * 当时所有筛选测试用的都是 {@code type=1}（点赞），
     * 而 1 在旧 switch 里是合法的。加一个新枚举值不会让任何既有测试变红 ——
     * <b>「白名单型校验」与「新增枚举值」天然冲突</b>，
     * 所以正确的做法是让校验读枚举本身，而不是在 switch 里重抄一遍数字。</p>
     */
    @Test
    @DisplayName("🔴 type=4（审核通知）能筛出审核通知，而不是静默变成「不筛选」")
    void reviewTypeFilterWorks() throws Exception {
        insertNotification(1L, RECEIVER, NotificationType.LIKE, 1L, ACTOR);
        insertNotification(2L, RECEIVER, NotificationType.REVIEW, 2L, ACTOR);

        mockMvc.perform(get("/api/interaction/notifications").param("type", "4")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].type").value(4));
    }

    /**
     * 反面对照：真的非法值（5、abc）仍当未筛，<b>返回全部</b>。
     *
     * <p>没有这条，上面那条可能因为「一律拒绝」而通过 ——
     * 那会让「审核通知」筛选器直接报 400，比现在更糟。</p>
     */
    @Test
    @DisplayName("🔴 反面对照：type=5 / abc 当未传（查全部），不是报错也不是空列表")
    void illegalTypeMeansAll() throws Exception {
        insertNotification(1L, RECEIVER, NotificationType.LIKE, 1L, ACTOR);
        insertNotification(2L, RECEIVER, NotificationType.REVIEW, 2L, ACTOR);

        mockMvc.perform(get("/api/interaction/notifications").param("type", "5")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        mockMvc.perform(get("/api/interaction/notifications").param("type", "abc")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    @DisplayName("isRead 空串 → 查全部（不是只查未读），否则界面上「已读通知丢了」")
    void emptyIsReadMeansAll() throws Exception {
        insertNotification(1L, RECEIVER, 1, 1L, ACTOR);
        jdbcTemplate.update("UPDATE notification SET is_read = 1 WHERE id = 1");

        mockMvc.perform(get("/api/interaction/notifications").param("isRead", "")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // 对照：isRead=1 只查已读
        mockMvc.perform(get("/api/interaction/notifications").param("isRead", "1")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // 对照：isRead=0 只查未读，这里应该是 0
        mockMvc.perform(get("/api/interaction/notifications").param("isRead", "0")
                        .with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("系统通知的 sender 是 null，不是空对象")
    void systemNotificationSenderIsNull() throws Exception {
        notificationService.notifySystem(RECEIVER, "系统维护");

        mockMvc.perform(get("/api/interaction/notifications").with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                // ⚠️ 契约 3.11 第 2 条：空对象会让前端渲染出空白方块
                .andExpect(jsonPath("$.data.records[0].sender").doesNotExist());
    }

    @Test
    @DisplayName("有触发者时 sender 内联昵称")
    void senderInlinedWithRealActor() throws Exception {
        insertNotification(1L, RECEIVER, 1, CONTENT_ID, ACTOR);
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(brief(ACTOR, "点赞的人"))));

        mockMvc.perform(get("/api/interaction/notifications").with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].sender.nickname").value("点赞的人"));
    }

    // ==================================================================
    // 未读数与已读
    // ==================================================================

    @Test
    @DisplayName("契约 3.10：未读数只数自己的")
    void unreadCountScopedToReceiver() throws Exception {
        insertNotification(1L, RECEIVER, 1, 1L, ACTOR);
        insertNotification(2L, RECEIVER, 1, 2L, ACTOR);
        insertNotification(3L, OTHER, 1, 3L, ACTOR);

        mockMvc.perform(get("/api/interaction/notifications/unread-count").with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(2));
    }

    @Test
    @DisplayName("契约 3.11：标记已读幂等，两次都 200，第二次不改别的行")
    void markReadIsIdempotentOverHttp() throws Exception {
        insertNotification(1L, RECEIVER, 1, 1L, ACTOR);

        mockMvc.perform(put("/api/interaction/notifications/{id}/read", 1L).with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(0));

        // 再标一次：用户重复点不该看到报错
        mockMvc.perform(put("/api/interaction/notifications/{id}/read", 1L).with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(0));
    }

    @Test
    @DisplayName("标别人的通知 → 改不动他的行（IDOR 防护）")
    void cannotMarkOthersNotification() throws Exception {
        insertNotification(1L, OTHER, 1, 1L, ACTOR);

        mockMvc.perform(put("/api/interaction/notifications/{id}/read", 1L).with(trustedUser(RECEIVER)))
                .andExpect(status().isOk());

        Integer isRead = jdbcTemplate.queryForObject("SELECT is_read FROM notification WHERE id = 1", Integer.class);
        // ⚠️ 去掉 SQL 里的 receiver_id 条件，这里就会变成 1 —— 全站通知可被遍历标记
        assertThat(isRead).as("别人的通知不能被我标已读").isZero();
    }

    @Test
    @DisplayName("全部已读只影响自己的")
    void markAllReadScopedToReceiver() throws Exception {
        insertNotification(1L, RECEIVER, 1, 1L, ACTOR);
        insertNotification(2L, RECEIVER, 1, 2L, ACTOR);
        insertNotification(3L, OTHER, 1, 3L, ACTOR);

        mockMvc.perform(put("/api/interaction/notifications/read-all").with(trustedUser(RECEIVER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unreadCount").value(0));

        Integer othersRead = jdbcTemplate.queryForObject(
                "SELECT is_read FROM notification WHERE id = 3", Integer.class);
        assertThat(othersRead).isZero();
    }

    @Test
    @DisplayName("未登录标已读 → 401")
    void anonymousCannotMarkRead() throws Exception {
        mockMvc.perform(put("/api/interaction/notifications/1/read"))
                .andExpect(status().isUnauthorized());
    }
}
