package com.codemark.interaction.controller;

import com.codemark.common.exception.ErrorCode;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.ContentLikeOutcomeVO;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.notify.NotificationType;
import com.codemark.common.result.Result;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.entity.Notification;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 3.1 / 3.2 的 HTTP 边界测试。
 *
 * <p>Seam：HTTP 接口。H2 真表 + MockMvc，身份走<b>网关可信头 + 真实拦截器链路</b>（服务内不解析 token，那是网关那道门的职责）。
 * 只有下游的 content-service 用替身（它不在本进程内）。</p>
 *
 * <p>为什么这层不可省：Service 单测证明不了「未登录会被拦」，
 * 而这条恰好是点赞这种写接口最要紧的行为（AGENT.md 红线：禁止匿名发弹幕/点赞）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentLikeControllerIntegrationTest {

    private static final long CONTENT_ID = 800L;
    private static final long USER_ID = 7L;

    /** 内容的作者：点赞通知的接收人，与点赞人（USER_ID）刻意不同 */
    private static final long AUTHOR_ID = 9L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private ContentFeignClient contentFeignClient;

    @MockBean
    private UserFeignClient userFeignClient;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentLike.class, Notification.class);
    }

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM content_like");
        jdbcTemplate.update("DELETE FROM notification");
    }

    @Test
    @DisplayName("契约 3.1：首次点赞 → liked=true，计数来自服务端")
    void likeReturnsLatestCount() throws Exception {
        when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1, AUTHOR_ID));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(1));

        verify(contentFeignClient).like(CONTENT_ID);
    }

    @Test
    @DisplayName("契约 3.1：重复点赞返回 200（幂等），且不改计数")
    void duplicateLikeReturns200AndDoesNotCount() throws Exception {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (1, ?, ?, '2026-10-05 10:00:00')", CONTENT_ID, USER_ID);
        when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(43));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(43));

        // 「重复点赞也返回 200」的正确性全在这条断言上：计数绝不能被改第二次
        verify(contentFeignClient, never()).like(anyLong());
    }

    @Test
    @DisplayName("契约 3.1：取消点赞 → liked=false，计数 -1")
    void unlikeDecrements() throws Exception {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (1, ?, ?, '2026-10-05 10:00:00')", CONTENT_ID, USER_ID);
        when(contentFeignClient.subLikeCount(CONTENT_ID)).thenReturn(Result.success(42));

        mockMvc.perform(delete("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(false))
                .andExpect(jsonPath("$.data.likeCount").value(42));
    }

    @Test
    @DisplayName("契约 3.1：未点赞时取消也是 200（幂等），不动计数")
    void unlikeWithoutLikeReturns200() throws Exception {
        when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(42));

        mockMvc.perform(delete("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(false));

        verify(contentFeignClient, never()).subLikeCount(anyLong());
    }

    @Test
    @DisplayName("契约 3.2：我的点赞状态")
    void statusEndpoint() throws Exception {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (1, ?, ?, '2026-10-05 10:00:00')", CONTENT_ID, USER_ID);

        mockMvc.perform(get("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true));
    }

    @Test
    @DisplayName("未登录点赞 → 401，且一个字节都不许写进库")
    void anonymousLikeIsRejected() throws Exception {
        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID))
                .andExpect(status().isUnauthorized());

        // 防的是「鉴权只挡了响应没挡住副作用」这种漏法
        org.junit.jupiter.api.Assertions.assertEquals(
                0L, (long) jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM content_like WHERE content_id = ?", Long.class, CONTENT_ID));
        verify(contentFeignClient, never()).like(anyLong());
    }

    @Test
    @DisplayName("只带 Authorization 不带可信头 → 仍然 401（服务内不认token，验签是网关的职责）")
    void authorizationHeaderAloneIsNotEnough() throws Exception {
        // 锁住信任模型：服务内拦截器只认 X-User-Id。
        // 如果哪天有人"顺手"改成在服务内解析 token，这条会红 ——
        // 那会让服务变成第二个验签点，密钥配置漂移就可能绕过网关。
        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .header("Authorization", "Bearer " + "whatever"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("content-service 说内容不存在 → 透传 2001")
    void propagatesContentNotFound() throws Exception {
        when(contentFeignClient.like(CONTENT_ID))
                .thenReturn(Result.fail(ErrorCode.CONTENT_NOT_FOUND));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2001));
    }

    /**
     * 模拟网关已完成验签并注入可信头。
     *
     * <p>为什么测试传X-User-Id 而不是 Authorization：服务内拦截器
     * <b>刻意不解析 token</b>，它只信任网关注入的头（双层鉴权，见
     * {@code UserContextInterceptor} 的信任模型说明）。token 的解析是网关那道门的职责。
     * 所以服务内这一层的正确 seam 是「可信头还原上下文」，
     * 传Authorization 反而是在测一件这个服务根本不做的事。</p>
     */
    private RequestPostProcessor trustedUserHeader() {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(USER_ID));
            return request;
        };
    }

    // ==================================================================
    // 决策 4：待审核 / 已下架的内容不允许被点赞
    // ==================================================================

    @Test
    @DisplayName("内容存在但不可见 → 报 2002，且一条点赞行都不许落库")
    void invisibleContentLikeIsRejected() throws Exception {
        when(contentFeignClient.like(CONTENT_ID))
                .thenReturn(Result.fail(ErrorCode.CONTENT_FORBIDDEN));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2002));

        // ⚠️ 只断言状态码是不够的：行若留下，用户会被记成"已点赞"，
        //    而计数里并没有这一票 —— 两侧不一致，且用户看不出来
        assertThat(likeRowCount())
                .as("被门禁拦下的点赞不能留下点赞行，否则会出现「已点赞但计数没涨」")
                .isZero();
    }

    @Test
    @DisplayName("已点赞过的不可见内容再点 → 仍然 200（重复点击不该看到报错）")
    void alreadyLikedInvisibleContentStillReturns200() throws Exception {
        givenLikeRow();
        when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(43));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(43));
    }

    @Test
    @DisplayName("不可见内容取消点赞 → 200（取消不经过可点赞校验，否则用户撤不掉）")
    void invisibleContentCanStillBeUnliked() throws Exception {
        givenLikeRow();
        when(contentFeignClient.subLikeCount(CONTENT_ID)).thenReturn(Result.success(42));

        mockMvc.perform(delete("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(false));
    }

    // ==================================================================
    // 契约 3.1 → 3.9：点赞必须真的发出通知
    //
    // 这几个用例就是本次故障的回归网：接线缺失时，点赞一切正常、
    // 日志一个错都没有，只有"作者永远收不到通知"这一件静默的事。
    // ==================================================================

    @Test
    @DisplayName("别人点赞我的内容 → 作者的通知中心出现一条点赞通知，触发者是点赞人")
    void likeNotifiesContentAuthor() throws Exception {
        when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1, AUTHOR_ID));
        lenient().when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(brief(USER_ID, "点赞的人"))));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk());

        // 断言走通知列表接口本身：这是用户唯一能看见「谁赞了我」的地方
        mockMvc.perform(get("/api/interaction/notifications").with(trustedUser(AUTHOR_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].type").value(NotificationType.LIKE))
                .andExpect(jsonPath("$.data.records[0].relatedId").value(String.valueOf(CONTENT_ID)))
                .andExpect(jsonPath("$.data.records[0].sender.nickname").value("点赞的人"));
    }

    @Test
    @DisplayName("自己点赞自己的内容 → 一条通知都不产生（最招人烦的那种 bug）")
    void likeDoesNotNotifySelf() throws Exception {
        when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1, USER_ID));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk());

        assertThat(notificationCount(USER_ID)).isZero();
    }

    @Test
    @DisplayName("同一个人对同一条内容重复点赞 → 只产生一条通知")
    void duplicateLikeNotifiesOnlyOnce() throws Exception {
        when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1, AUTHOR_ID));
        when(contentFeignClient.getLikeCount(CONTENT_ID)).thenReturn(Result.success(43));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID).with(trustedUserHeader()))
                .andExpect(status().isOk());
        // 第二次走「已点过」早退路径
        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID).with(trustedUserHeader()))
                .andExpect(status().isOk());

        assertThat(notificationCount(AUTHOR_ID))
                .as("重复点赞不能刷出第二条通知，否则作者的通知中心会被同一个人刷屏")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("内容作者查不到 → 点赞照常成功且不发通知（通知是旁路，不能反过来拖垮点赞）")
    void likeStillSucceedsWhenAuthorUnknown() throws Exception {
        when(contentFeignClient.like(CONTENT_ID)).thenReturn(likeSucceeded(1, null));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true));

        assertThat(notificationCount(AUTHOR_ID)).isZero();
    }

    private RequestPostProcessor trustedUser(long userId) {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(userId));
            return request;
        };
    }

    private static UserBriefVO brief(long id, String nickname) {
        UserBriefVO v = new UserBriefVO();
        v.setId(id);
        v.setNickname(nickname);
        return v;
    }

    /** 内容侧点赞成功：最新计数 + 作者（authorId 传 null = 内容刚被删、作者查不到） */
    private static Result<ContentLikeOutcomeVO> likeSucceeded(int likeCount, Long authorId) {
        ContentLikeOutcomeVO outcome = new ContentLikeOutcomeVO();
        outcome.setLikeCount(likeCount);
        outcome.setAuthorId(authorId);
        return Result.success(outcome);
    }

    private void givenLikeRow() {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (1, ?, ?, '2026-10-05 10:00:00')", CONTENT_ID, USER_ID);
    }

    private long likeRowCount() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM content_like WHERE content_id = ?", Long.class, CONTENT_ID);
    }

    private long notificationCount(long receiverId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE receiver_id = ?", Long.class, receiverId);
    }
}