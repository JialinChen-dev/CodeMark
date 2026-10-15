package com.codemark.content.controller;

import com.codemark.common.feign.InteractionFeignClient;
import com.codemark.content.service.ContentReviewService;
import com.codemark.content.service.ContentReviewServiceImpl;
import com.codemark.content.service.ContentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 4.1 / 4.2 的 HTTP 边界测试（Day24）。
 *
 * <p>Seam：HTTP 接口（已与用户确认）。H2 真表 + MockMvc，
 * 身份走<b>网关可信头 + 真实拦截器链路</b>，
 * 只有下游 interaction-service 用替身（它不在本进程内）。</p>
 *
 * <h3>⚠️ 这份测试要证明的东西分三层，缺一层就留一个洞</h3>
 * <ol>
 *   <li><b>路径一字不差</b>（网关按 {@code Path=/api/content/**} 路由，
 *       服务内映射不一致就是 404，还会被全局异常处理器吞成 500）；</li>
 *   <li><b>两道门都真的在</b>：网关那道这里测不到（不过网关），
 *       所以只靠 {@code UserContextInterceptor} 的第二道门 ——
 *       它是唯一能在本层测到的防线；</li>
 *   <li><b>operatorId 取自可信头而不是请求体</b>：
 *       伪造它等于让审计里出现「谁做的」与「实际谁做的」不一致。</li>
 * </ol>
 *
 * <h3>为什么 {@code reviewService} 用真 bean 而不 mock</h3>
 * <p>3.9 提到的反模式在本类要格外注意：
 * mock 掉被测的 Service 会连带屏蔽装配期问题
 * （缺 Mapper Bean、缺 Feign 配置这类错误在测试里<b>完全看不见</b>）。
 * 所以这里只 mock 下游的 {@link InteractionFeignClient}，
 * {@link ContentReviewServiceImpl} 是真 bean —— 它走真 SQL、真状态机、真审计表。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminContentReviewIntegrationTest {

    private static final long CONTENT_ID = 500L;
    private static final long AUTHOR_ID = 7L;
    private static final long ADMIN_ID = 99L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 只 mock 协作对象（跨库调用），被测的审核 Service 是真 bean */
    @MockBean
    private InteractionFeignClient interactionFeignClient;

    @Autowired
    private ContentService contentService;

    @Autowired
    private ContentReviewService reviewService;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content_review_log");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("""
                INSERT INTO content (id, user_id, title, type, content_text, status,
                                      view_count, like_count, comment_count, created_at, updated_at)
                VALUES (500, 7, '待审的一篇图文', 1, '正文内容', 0, 0, 0, 0, NOW(), NOW())
                """);
        jdbcTemplate.update("""
                INSERT INTO content (id, user_id, title, type, content_text, status,
                                      view_count, like_count, comment_count, created_at, updated_at)
                VALUES (501, 8, '已经发布的一篇', 1, '正文内容', 1, 0, 0, 0, NOW(), NOW())
                """);
    }

    // ============================================================
    // 路径与两道门
    // ============================================================

    @Test
    @DisplayName("契约 4.1：GET /api/admin/contents 返回 200")
    void listUsesExactContractPath() throws Exception {
        mockMvc.perform(get("/api/admin/contents").with(adminUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("🔴 4.1 未登录（无 X-User-Id）→ 401")
    void rejectsAnonymousList() throws Exception {
        mockMvc.perform(get("/api/admin/contents"))
                .andExpect(jsonPath("$.code").value(401));
    }

    /**
     * 🔴 第二道门的核心用例：已登录但不是管理员 → 403。
     *
     * <p>而它<b>只可能</b>被 {@code UserContextInterceptor} 挡住 ——
     * 网关那道门不过网关。所以这条测试是那道门唯一的自动化守护。</p>
     */
    @Test
    @DisplayName("🔴 4.1 已登录但角色是 user → 403（第二道门在拦）")
    void rejectsNonAdminList() throws Exception {
        mockMvc.perform(get("/api/admin/contents")
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "user")
                        .header("X-Roles-Verified", "true"))
                .andExpect(jsonPath("$.code").value(4003));
    }

    /**
     * 🔴 反面对照：{@code X-Roles-Verified=true} 但 roles 里没有 admin → 仍然 403。
     *
     * <p>这是「两条判据都要满足」里最容易漏掉的一条：
     * 只判 verified 会让任何人加个头就变管理员，
     * 只判 roles 会放过「token 里声明是 admin 但其实没查库」的情况 ——
     * 降权后的旧 token 声明里仍然是 admin。</p>
     */
    @Test
    @DisplayName("🔴 反面对照：verified=true 但 roles 不是 admin → 仍 403")
    void rejectsVerifiedButNotAdmin() throws Exception {
        mockMvc.perform(get("/api/admin/contents")
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "user")
                        .header("X-Roles-Verified", "true"))
                .andExpect(jsonPath("$.code").value(4003));
    }

    /**
     * ⚠️ {@code X-Roles-Verified} 缺失（= false）也要拒。
     *
     * <p>网关对普通路径写的就是 false，所以「没这个头」与「这个头是 false」
     * 必须同等对待 —— 用 {@code Boolean.parseBoolean} 天然满足：
     * null 和 "false" 都返回 false。</p>
     */
    @Test
    @DisplayName("🔴 roles 里有 admin 但 X-Roles-Verified 缺失 → 仍 403（fail-close）")
    void rejectsAdminRoleWithoutVerifiedFlag() throws Exception {
        mockMvc.perform(get("/api/admin/contents")
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "admin"))
                .andExpect(jsonPath("$.code").value(4003));
    }

    /**
     * 🔴 4.2 已登录但非管理员 → 403，且<b>什么痕迹都没留下</b>。
     *
     * <p>⚠️ 这里刻意<b>不</b>用 {@code verify(reviewService, never())}：
     * {@code reviewService} 是真 bean（见类注释），
     * 对它 verify 会抛 {@code NotAMock}。
     * 而「Service 一个方法都没被调」这个断言用<b>副作用</b>表达才更真实：
     * 查 status 与审计表，正是「调了会留下什么」的反面。</p>
     */
    @Test
    @DisplayName("🔴 4.2 已登录但非管理员 → 403，且 status 与审计表都没动")
    void rejectsNonAdminReview() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .header("X-User-Id", "5")
                        .header("X-User-Roles", "user")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(jsonPath("$.code").value(4003));

        assertThat(statusOf(CONTENT_ID)).as("被拒的请求不能改状态").isEqualTo(0);
        assertThat(auditRows()).as("被拒的请求不能写审计").isZero();
    }

    @Test
    @DisplayName("🔴 4.2 未登录 → 401")
    void rejectsAnonymousReview() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(jsonPath("$.code").value(401));

        assertThat(statusOf(CONTENT_ID)).isEqualTo(0);
    }

    // ============================================================
    // 4.2 审核：契约字段与操作人来源
    // ============================================================

    @Test
    @DisplayName("🟢 4.2 管理员通过 → 200，operatorId 取自可信头 99")
    void allowsAdminReview() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(500))
                .andExpect(jsonPath("$.data.status").value(1));

        assertThat(statusOf(CONTENT_ID)).isEqualTo(1);
    }

    /**
     * 🔴 请求体带 operatorId → 无效，审计里的操作人必须是 99。
     *
     * <p>两道防线叠在一起：
     * {@code ContentReviewRequest} 上<b>根本没有</b>这个字段（Jackson 直接忽略），
     * 而且 Controller 只从 {@code UserContextHolder} 取。
     * 契约里没有的字段，读文档的人就不会想到它。</p>
     */
    @Test
    @DisplayName("🔴 请求体伪造 operatorId → 审计里仍是 99")
    void operatorIdCannotBeForged() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1,\"operatorId\":1}"))
                .andExpect(status().isOk());

        assertThat(operatorIdOf())
                .as("审计里的 operator_id 必须来自可信头，而不是请求体")
                .isEqualTo(ADMIN_ID);
    }

    @Test
    @DisplayName("🟢 4.2 下架带理由 → 理由 trim 后写进审计")
    void offShelfRecordsTrimmedReason() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":2,\"reason\":\"  涉嫌抄袭  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(2));

        assertThat(statusOf(CONTENT_ID)).isEqualTo(2);
        assertThat(reasonOf()).isEqualTo("涉嫌抄袭");
    }

    /**
     * 🔴 下架不给理由 → 4002，且<b>状态一个字都没改</b>。
     *
     * <p>「一个字都没改」是这条断言的价值所在：
     * 只断言返回 4002 的话，一个「先改状态再校验理由」的实现也能通过 ——
     * 而那会留下「状态已改但没通知作者」的半截数据。</p>
     */
    @Test
    @DisplayName("🔴 下架不给理由 → 4002，且 status 仍是 0（校验在写之前）")
    void offShelfWithoutReasonWritesNothing() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":2,\"reason\":\"   \"}"))
                .andExpect(jsonPath("$.code").value(4002));

        assertThat(statusOf(CONTENT_ID))
                .as("先改后校验会留下「状态已改、作者没收到通知」的半截数据")
                .isEqualTo(0);
        assertThat(auditRows()).as("校验失败时不该写审计").isZero();
    }

    /** status=0（改回待审）被拒：会让审计失去意义（看起来像系统抖动） */
    @Test
    @DisplayName("🔴 status=0 → 2005，且什么都没写")
    void targetStatusZeroRejected() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":0,\"reason\":\"随便\"}"))
                .andExpect(jsonPath("$.code").value(2005));

        assertThat(statusOf(CONTENT_ID)).isEqualTo(0);
        assertThat(auditRows()).isZero();
    }

    /**
     * status 缺失 → <b>400</b>，而不是当 0 处理。
     *
     * <p>⚠️ 期望 400 而不是 4002，这是 Spec 轴 review 一度建议改掉的：
     * 它认为「下架没填理由」返回 4002，所以「status 没填」也该统一成 4002。
     * 但契约 0.5 的错误码表把「参数校验失败 / {@code @Valid} 不通过 / 必填缺失」
     * 明确登记为 {@code 400} —— 一字对应本方法。</p>
     *
     * <p><b>而「下架没填理由」返回 4002 是对的</b>：
     * 那条校验写在 Service 里，依据的是契约 4.2 的业务规则（trim 后非空），
     * 不是 {@code @Valid} 的字段级约束。<b>两条路径、两类语义、不同码。</b></p>
     */
    @Test
    @DisplayName("🔴 status 字段缺失 → 400（契约 0.5：@Valid 不通过），不是「当作 0」")
    void missingStatusRejected() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"没有 status\"}"))
                .andExpect(jsonPath("$.code").value(400));

        assertThat(statusOf(CONTENT_ID)).isEqualTo(0);
    }

    /** 内容不存在 → 2001 */
    @Test
    @DisplayName("内容不存在 → 2001")
    void missingContentReturnsNotFound() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", 9999L)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(jsonPath("$.code").value(2001));
    }

    // ============================================================
    // 4.2 跨库通知：actor 必须是管理员，且失败绝不能回滚审核
    // ============================================================

    /**
     * 🔴 actor 必须是管理员而不是作者。
     *
     * <p>填错的话 receiver 与 actor 都是作者，
     * interaction-service 会走「自己操作自己不通知」直接 return ——
     * 通知被<b>静默丢弃</b>且不打日志，作者永远不知道自己过了还是被驳回。</p>
     */
    @Test
    @DisplayName("🔴 通知的 actor 是管理员 99，不是作者 7")
    void notificationActorIsTheAdminNotTheAuthor() throws Exception {
        when(interactionFeignClient.createNotification(anyLong(), anyLong(), anyInt(),
                anyString(), anyLong())).thenReturn(com.codemark.common.result.Result.success(1L));

        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .with(adminUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isOk());

        verify(interactionFeignClient).createNotification(
                eq(AUTHOR_ID), eq(CONTENT_ID), anyInt(), anyString(), eq(ADMIN_ID));
    }

    /** 通知失败绝不能回滚审核：状态已提交，回滚不了也不该假装失败 */
    @Test
    @DisplayName("🟢 通知发失败 → 审核照样成功（跨库失败只记日志）")
    void notificationFailureDoesNotRollBackReview() {
        when(interactionFeignClient.createNotification(anyLong(), anyLong(), anyInt(),
                anyString(), anyLong())).thenThrow(new RuntimeException("connection refused"));

        var result = reviewService.review(CONTENT_ID, (byte) 1, null, ADMIN_ID);

        assertThat(result.getStatus()).isEqualTo((byte) 1);
        assertThat(statusOf(CONTENT_ID)).isEqualTo(1);
        assertThat(auditRows()).as("审核已完成，审计必须在").isEqualTo(1);
    }

    // ============================================================
    // 4.1 列表：默认只看待审核
    // ============================================================

    @Test
    @DisplayName("🔴 4.1 不传 status → 只返回待审核（已发布的不该出现在审核队列里）")
    void listDefaultsToPendingOnly() throws Exception {
        mockMvc.perform(get("/api/admin/contents").with(adminUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value(500));
    }

    @Test
    @DisplayName("🟢 4.1 status=all → 全部内容（待审 + 已发布）")
    void listWithAllReturnsEverything() throws Exception {
        mockMvc.perform(get("/api/admin/contents").param("status", "all").with(adminUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    @DisplayName("🔴 4.1 非法 status 与「不传」同义（都是待审核），不是「查不到东西」")
    void illegalStatusFallsBackToPending() throws Exception {
        mockMvc.perform(get("/api/admin/contents").param("status", "abc").with(adminUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    // ============================================================
    // helpers
    // ============================================================

    /**
     * 管理员可信头。
     *
     * <p>头名一律用 {@code AuthHeaders} 常量，<b>不写字符串字面量</b>：
     * 这条链路上已经踩过「Controller 读 X-User-Role 单数、
     * 网关写 X-User-Roles 复数」导致权限永远不生效的坑。
     * 测试里的头如果也写错字面量，就会变成一个「假网关」，掩盖同一个 bug。</p>
     */
    private RequestPostProcessor adminUser() {
        return request -> {
            request.addHeader(com.codemark.common.auth.AuthHeaders.X_USER_ID,
                    String.valueOf(ADMIN_ID));
            request.addHeader(com.codemark.common.auth.AuthHeaders.X_USER_ROLES, "user,admin");
            request.addHeader(com.codemark.common.auth.AuthHeaders.X_ROLES_VERIFIED, "true");
            return request;
        };
    }

    private Integer statusOf(long id) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM content WHERE id = ?", Integer.class, id);
    }

    private Long operatorIdOf() {
        return jdbcTemplate.queryForObject(
                "SELECT operator_id FROM content_review_log WHERE content_id = ?",
                Long.class, CONTENT_ID);
    }

    private String reasonOf() {
        return jdbcTemplate.queryForObject(
                "SELECT reason FROM content_review_log WHERE content_id = ?",
                String.class, CONTENT_ID);
    }

    private int auditRows() {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM content_review_log WHERE content_id = ?",
                Integer.class, CONTENT_ID);
        return n == null ? 0 : n;
    }
}
