package com.codemark.interaction.controller;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.feign.UserFeignClient;
import com.codemark.common.result.Result;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.support.MybatisPlusTestSupport;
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
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 3.3–3.5 的 HTTP 边界测试（Day22）。
 *
 * <p>Seam：HTTP 接口（已与用户确认）。H2 真表 + MockMvc，身份走<b>网关可信头 + 真实拦截器链路</b>，
 * 只有下游 user-service 用替身（它不在本进程内）。</p>
 *
 * <h3>为什么这层不可省</h3>
 * <ul>
 *   <li><b>路径必须一字不差</b>：控制器此前挂着类级 {@code @RequestMapping("/content-comment")}，
 *       网关不会去掉这个前缀 → 404。这个错<b>不会让任何单测变红</b>
 *       （Service 层根本不经过 HTTP 映射），而且 404 会被全局异常处理器吞成 500。</li>
 *   <li><b>未登录必须 401</b>：Service 单测证明不了，因为它是直接传 userId 调进去的。</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentCommentControllerIntegrationTest {

    private static final long CONTENT_ID = 800L;
    private static final long USER_ID = 7L;
    private static final long OTHER_USER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private UserFeignClient userFeignClient;

    /** 删除评论时用它取内容作者。刻意给替身而不是不 mock：
     * 不 mock 会走 Feign 真调用，在本进程里必然连接失败 → 降级成 null，
     * 而 null 会让「内容作者」那条权限也一起失效，测的就不是想测的东西了。 */
    @MockBean
    private ContentFeignClient contentFeignClient;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentComment.class);
    }

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM content_comment");
    }

    private void insertComment(long id, long userId, long parentId, String content) {
        jdbcTemplate.update("INSERT INTO content_comment "
                        + "(id, content_id, user_id, parent_id, reply_user_id, content, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, NULL, ?, 0, '2026-10-08 10:00:00', '2026-10-08 10:00:00')",
                id, CONTENT_ID, userId, parentId, content);
    }

    private static UserBriefVO brief(long id, String nickname) {
        UserBriefVO v = new UserBriefVO();
        v.setId(id);
        v.setNickname(nickname);
        return v;
    }

    // ==================================================================
    // 出参一致性：新建路径与列表路径必须组装出同一个形状
    // ==================================================================

    @Test
    @DisplayName("🔴 新建的回复带 replyUserNickname —— 与列表接口的出参形状一致")
    void createReturnsReplyUserNickname() throws Exception {
        // 根评论是别人的，我要回复它
        insertComment(1L, OTHER_USER, 0L, "根评论");

        // 关键前提：create 走的是 Controller 里那个独立的 toVO，
        // 不是列表用的 assemble —— 两条路径各自组装，最容易只改一条。
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(brief(OTHER_USER, "被回复的人"))));

        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID
                                + ",\"content\":\"我的回复\",\"parentId\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.parentId").value("1"))
                // 不填的话前端 CommentItem 里 `v-if="comment.replyUserNickname"`
                // 判 false，「回复 @某人」这一整块不渲染 ——
                // 用户刚发的回复看不出在回复谁，只是一句孤零零的话。
                .andExpect(jsonPath("$.data.replyUserNickname").value("被回复的人"));
    }

    @Test
    @DisplayName("新建的根评论 replyUserNickname 是 null（不是空串）")
    void createRootHasNullReplyUserNickname() throws Exception {
        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID + ",\"content\":\"根\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replyUserNickname").isEmpty())
                .andExpect(jsonPath("$.data.parentId").value("0"));
    }

    // ==================================================================
    // 路径：这层测试存在的第一理由
    // ==================================================================

    @Test
    @DisplayName("契约 3.3：GET /api/interaction/comments 返回 200（路径一字不差）")
    void listUsesExactContractPath() throws Exception {
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of()));

        mockMvc.perform(get("/api/interaction/comments").param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("契约 3.4：POST /api/interaction/comments 返回 200（旧前缀 /content-comment 必须 404）")
    void createUsesExactContractPath() throws Exception {
        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID + ",\"content\":\"第一条评论\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.content").value("第一条评论"));

        // 类级 @RequestMapping 曾挂在 /content-comment 上。这个请求必须 404 ——
        // 如果它返回 200，说明前缀又被挂回来了，而网关剥不掉它。
        mockMvc.perform(post("/content-comment")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID + ",\"content\":\"x\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("契约 3.5：DELETE /api/interaction/comments/{id} 逻辑删除，幂等")
    void deleteIsIdempotentOverHttp() throws Exception {
        insertComment(1L, USER_ID, 0L, "我的评论");

        mockMvc.perform(delete("/api/interaction/comments/{id}", 1L)
                        .param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk());

        // 再删一次不报错
        mockMvc.perform(delete("/api/interaction/comments/{id}", 1L)
                        .param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk());

        // status 必须是 1（逻辑删），行还在
        Integer status = jdbcTemplate.queryForObject(
                "SELECT status FROM content_comment WHERE id = 1", Integer.class);
        assertThat(status).as("逻辑删除：行还在，status 变 1").isEqualTo(1);
    }

    // ==================================================================
    // 折叠：真库验一遍，不能只靠 mock
    // ==================================================================

    @Test
    @DisplayName("折叠在真库上成立：回复回复 → parent_id 归一到根，reply_user_id 是被回复者")
    void foldingHoldsAgainstRealDatabase() throws Exception {
        insertComment(100L, OTHER_USER, 0L, "根评论 A");       // id=100 是根
        insertComment(101L, OTHER_USER + 1, 100L, "回复 B");    // id=101 是 A 的回复

        // 别人的用户点 B 的回复按钮
        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID
                                + ",\"content\":\"回复回复\",\"parentId\":\"101\"}"))
                .andExpect(status().isOk());

        Long parentId = jdbcTemplate.queryForObject(
                "SELECT parent_id FROM content_comment WHERE content = '回复回复'", Long.class);
        Long replyUserId = jdbcTemplate.queryForObject(
                "SELECT reply_user_id FROM content_comment WHERE content = '回复回复'", Long.class);

        // ↓ 只有真库才验得出来：mock 掉 mapper 时 SQL 根本没执行
        assertThat(parentId).as("必须归一到根 100，存 101 会变成第三层").isEqualTo(100L);
        assertThat(replyUserId).as("记真实被回复者 B 的作者").isEqualTo(OTHER_USER + 1);
    }

    @Test
    @DisplayName("根评论落库时 parent_id 是 0 哨兵值，不是 null")
    void rootCommentStoresZeroSentinel() throws Exception {
        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID + ",\"content\":\"根\"}"))
                .andExpect(status().isOk());

        Long parentId = jdbcTemplate.queryForObject(
                "SELECT parent_id FROM content_comment WHERE content = '根'", Long.class);
        // DDL 是 NOT NULL DEFAULT 0：存 null 会直接 BadSqlGrammarException
        assertThat(parentId).isEqualTo(0L);
    }

    // ==================================================================
    // 分页口径：真库验「3 根 + 97 回复」
    // ==================================================================

    @Test
    @DisplayName("真库分页：3 根 + 97 回复时 total 是 3，records 长度是 3")
    void realDatabaseTotalCountsRootsOnly() throws Exception {
        for (long i = 1; i <= 3; i++) {
            insertComment(i, OTHER_USER, 0L, "根" + i);
        }
        for (long i = 0; i < 97; i++) {
            insertComment(1000L + i, OTHER_USER + 1, 1L, "回复" + i);
        }
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(brief(OTHER_USER, "作者"))));

        mockMvc.perform(get("/api/interaction/comments").param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk())
                // ↓ 这两个数字各自都对，放在一起才暴露口径错
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records.length()").value(3))
                .andExpect(jsonPath("$.data.pages").value(1))
                // 按 id 定位那条有回复的根评论 —— 不能写 records[0]：
                // 本用例所有行 created_at 相同，排序是 created_at DESC, id DESC，
                // records[0] 是 id=3（0 条回复）。写死下标会把「排序」和「分组」两个变量混在一起。
                .andExpect(jsonPath("$.data.records[?(@.id=='1')].replyCount").value(97))
                .andExpect(jsonPath("$.data.records[?(@.id=='1')].replies").isArray())
                // 另外两条根评论的 replies 仍是空数组，不是 null
                .andExpect(jsonPath("$.data.records[?(@.id=='2')].replies.length()").value(0));
    }

    @Test
    @DisplayName("没有回复时 replies 是空数组而不是 null")
    void emptyRepliesSerializeAsArray() throws Exception {
        insertComment(1L, OTHER_USER, 0L, "孤零零");
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(brief(OTHER_USER, "作者"))));

        mockMvc.perform(get("/api/interaction/comments").param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk())
                // null 序列化成 null，前端 v-for 直接抛 TypeError 白屏
                .andExpect(jsonPath("$.data.records[0].replies").isArray())
                .andExpect(jsonPath("$.data.records[0].replies.length()").value(0))
                .andExpect(jsonPath("$.data.records[0].replyCount").value(0));
    }

    // ==================================================================
    // 登录态
    // ==================================================================

    @Test
    @DisplayName("未登录发评论 → 401（Service 单测证明不了这条）")
    void anonymousCannotComment() throws Exception {
        mockMvc.perform(post("/api/interaction/comments")
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID + ",\"content\":\"匿名\"}"))
                .andExpect(status().isUnauthorized());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM content_comment", Integer.class))
                .as("401 时一个字都不许落库").isZero();
    }

    @Test
    @DisplayName("user-service 挂掉时评论区仍可用（降级成占位昵称）")
    void survivesUserServiceOutage() throws Exception {
        insertComment(1L, OTHER_USER, 0L, "评论还在");
        when(userFeignClient.getBriefs(anyList()))
                .thenThrow(new RuntimeException("connection refused"));

        mockMvc.perform(get("/api/interaction/comments").param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].user.id").value(String.valueOf(OTHER_USER)));
    }

    @Test
    @DisplayName("🔴 user-service 挂掉时发评论仍成功（新增的组装调用也必须降级）")
    void createSurvivesUserServiceOutage() throws Exception {
        // 这条是 Day25 补的：create 从「不取昵称」改成「走 CommentAssembler」，
        // 凭空多了一次跨服务调用。如果那次调用不降级，
        // user-service 抖一下会让**发评论整个失败** ——
        // 而列表只是昵称显示成占位，用户至少还能写评论。
        // 一次旁路数据源挂掉导致主功能不可用，是最不该有的降级方向。
        insertComment(1L, OTHER_USER, 0L, "别人的评论");
        when(userFeignClient.getBriefs(anyList()))
                .thenThrow(new RuntimeException("connection refused"));

        mockMvc.perform(post("/api/interaction/comments")
                        .with(trustedUser(USER_ID))
                        .contentType("application/json")
                        .content("{\"contentId\":" + CONTENT_ID
                                + ",\"content\":\"user-service 挂了也要能发\",\"parentId\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                // 评论真的落库了 —— 降级只该影响昵称，不该影响写入
                .andExpect(jsonPath("$.data.id").isNotEmpty())
                .andExpect(jsonPath("$.data.content").value("user-service 挂了也要能发"));
    }

    // ==================================================================
    // 🔴 管理员删除：头名字对不上，整条链路是断的
    // ==================================================================

    /**
     * 🔴 review 之后查出来的真 bug：Controller 读的是 {@code X-User-Role}（单数），
     * 而网关写的是 {@code X-User-Roles}（复数，逗号分隔）——
     * {@code AuthHeaders} 里也只有 {@code X_USER_ROLES} 一个常量，
     * 单数版本只作为 {@code FORGEABLE_HEADERS} 里一个「待清除的伪造变体」存在。
     *
     * <p>所以 {@code role} 永远是 null，{@code isAdmin} 永远是 false，
     * <b>管理员根本删不掉别人的评论</b>。而它不报错：接口返回 3008
     * 「评论不存在」，管理员看到的是「这条评论已经被删了」，
     * 不会想到是权限判定失效。</p>
     *
     * <p>这比 review 原本说的「isAdmin 可伪造」严重 ——
     * 不是「太容易通过」，而是「永远不通过」。
     * 后者更难被发现：可伪造至少在攻击时才会暴露，
     * 永远为 false 只会表现为「管理员偶尔删不掉」，
     * 而人会归因成「这条评论是不是已经没了」。</p>
     */
    @Test
    @DisplayName("🔴 管理员（非评论作者、非内容作者）能删评论 —— 网关写的是 X-User-Roles 复数头")
    void adminCanDeleteAnyComment() throws Exception {
        insertComment(200L, OTHER_USER, 0L, "别人的评论");
        when(contentFeignClient.getStats(anyList())).thenReturn(Result.success(List.of()));
        // 内容作者是 USER_ID，所以这里只有「管理员」这一条路能删成功
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of()));

        mockMvc.perform(delete("/api/interaction/comments/{id}", 200L)
                        .param("contentId", String.valueOf(CONTENT_ID))
                        .with(adminUser(9L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        Integer status = jdbcTemplate.queryForObject(
                "SELECT status FROM content_comment WHERE id = 200", Integer.class);
        assertThat(status)
                .as("读单数头 X-User-Role 时永远拿不到 admin，管理员这条权限形同虚设")
                .isEqualTo(1);
    }

    /**
     * 反面对照证词：<b>普通用户</b>删别人的评论必须仍被拒。
     *
     * <p>没有这条，上面那条可能是因为「所有头都当 admin」而通过的 ——
     * 那比原来的 bug 更糟：任何登录用户都能删任何评论。</p>
     */
    @Test
    @DisplayName("🔴 反面对照：普通用户删别人的评论仍然 3008（不能因为修 bug 变成人人可删）")
    void normalUserStillCannotDeleteOthersComment() throws Exception {
        insertComment(300L, OTHER_USER, 0L, "别人的评论");
        when(contentFeignClient.getStats(anyList())).thenReturn(Result.success(List.of()));
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of()));

        mockMvc.perform(delete("/api/interaction/comments/{id}", 300L)
                        .param("contentId", String.valueOf(CONTENT_ID))
                        .with(trustedUser(USER_ID)))
                .andExpect(jsonPath("$.code").value(3008));

        Integer status = jdbcTemplate.queryForObject(
                "SELECT status FROM content_comment WHERE id = 300", Integer.class);
        assertThat(status).as("普通用户不该删得掉别人的评论").isEqualTo(0);
    }

    private RequestPostProcessor trustedUser(long userId) {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(userId));
            request.addHeader(AuthHeaders.X_USER_ROLES, "user");
            return request;
        };
    }

    /**
     * 管理员请求头，<b>用网关真实写入的名字</b>（{@code X-User-Roles} 复数）。
     *
     * <p>刻意不写单数版本：测试里的头必须模拟网关实际发出的样子，
     * 否则测试自己就成了「假网关」—— 它会掩盖掉头名字对不上的 bug。</p>
     */
    private RequestPostProcessor adminUser(long userId) {
        return request -> {
            request.addHeader("X-User-Id", String.valueOf(userId));
            request.addHeader(AuthHeaders.X_USER_ROLES, "user,admin");
            request.addHeader(AuthHeaders.X_ROLES_VERIFIED, "true");
            return request;
        };
    }
}
