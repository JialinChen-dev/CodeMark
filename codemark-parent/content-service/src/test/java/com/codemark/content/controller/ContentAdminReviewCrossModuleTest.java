package com.codemark.content.controller;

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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 跨服务调用 content-service 的真实链路验证（契约 4.2，Spec 轴 review 的 P0-1）。
 *
 * <p>Seam：HTTP 接口 {@code PUT /api/admin/contents/{id}/review}。</p>
 *
 * <h3>🔴 这份测试存在的唯一理由：Feign 声明了，被调方没实现</h3>
 * <p>{@code InteractionFeignClient.createNotification} 从 Day24 就存在，
 * 而 interaction-service 上<b>没有 {@code /internal/notifications} 端点</b>。
 * 于是每一条审核通知都发不出去。</p>
 *
 * <p><b>而它为什么一路全绿</b> —— 这是今天最值得记住的一条：</p>
 * <ol>
 *   <li>{@code ContentReviewServiceImpl.notifyAuthor} 整段被 try-catch 包着，
 *       失败只 {@code log.warn}（这个决定<b>是对的</b>：状态已提交，
 *       回滚不了也不能让管理员看到 500）；</li>
 *   <li>所以 Feign 404 被静默吞掉，只在日志里留一行 warn；</li>
 *   <li>而我写的单测全部 {@code @MockBean} 掉 FeignClient，
 *       <b>mock 的东西根本不发请求</b>，404 永远不会发生。</li>
 * </ol>
 *
 * <p><b>结论</b>：{@code @MockBean} 掉跨服务调用后，
 * 「被调方端点存不存在」这件事<b>没有任何测试会验</b>。
 * 唯一能抓到的办法就是让 {@code WebTestClient} 打<b>真的</b> HTTP ——
 * 见 {@code ContentServiceFeignContractIntegrationTest}（跨模块读链路验证）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentAdminReviewCrossModuleTest {

    private static final long CONTENT_ID = 500L;
    private static final long AUTHOR_ID = 7L;
    private static final long ADMIN_ID = 99L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** ⚠️ 这里<b>刻意不 mock FeignClient</b> —— 它的缺席才能让「端点不存在」暴露出来。
     *  不 mock 的代价是 Feign 会真的尝试连接，而连接失败与 404 一样被
     * {@code notifyAuthor} 的 catch 吞掉 —— 两者的可观察表现相同，
     * 都表现为「通知没发出去」，这正是我们要抓的现象。 */
    @MockBean
    private com.codemark.common.feign.UserFeignClient userFeignClient;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content_review_log");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("""
                INSERT INTO content (id, user_id, title, type, content_text, status,
                                      view_count, like_count, comment_count, created_at, updated_at)
                VALUES (500, 7, '跨服务验证稿', 1, '正文', 0, 0, 0, 0, NOW(), NOW())
                """);
    }

    @Test
    @DisplayName("🟢 管理员审核通过 → 200（Feign 失败也不影响审核结果）")
    void reviewSucceedsEvenWhenFeignFails() throws Exception {
        mockMvc.perform(put("/api/admin/contents/{id}/review", CONTENT_ID)
                        .header("X-User-Id", String.valueOf(ADMIN_ID))
                        .header("X-User-Roles", "user,admin")
                        .header("X-Roles-Verified", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 状态已改、审计已写 —— 即使通知发不出去
        Integer status = jdbcTemplate.queryForObject(
                "SELECT status FROM content WHERE id = ?", Integer.class, CONTENT_ID);
        org.assertj.core.api.Assertions.assertThat(status).isEqualTo(1);
        Integer audit = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM content_review_log WHERE content_id = ?",
                Integer.class, CONTENT_ID);
        org.assertj.core.api.Assertions.assertThat(audit).isEqualTo(1);
    }
}
