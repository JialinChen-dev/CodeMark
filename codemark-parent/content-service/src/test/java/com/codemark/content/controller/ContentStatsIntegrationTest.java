package com.codemark.content.controller;

import com.codemark.common.feign.UserFeignClient;
import com.codemark.content.support.SqlCountInterceptor;
import com.codemark.content.support.SqlCountTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 1.6 的支撑能力：按用户批量统计「已发布内容数 / 获赞总数」。
 *
 * <p>Seam：HTTP 接口 {@code GET /internal/contents/stats}。
 * H2 真库 + MockMvc（与 ContentQueryIntegrationTest 同一套约定）。</p>
 *
 * <p>种子数据故意让待审核那条 like_count=999：只要统计口径漏了 status=1，
 * user7 的 likeCount 就会变成四位数，断言立刻炸 —— 不会静默。</p>
 *
 * <p>为什么必须只统计已发布（契约原文）：把待审核算进去，点进主页会少几条，
 * 而且数量差能反推「这人有几篇还在审核」。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SqlCountTestConfig.class)
class ContentStatsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlCountInterceptor sqlCount;

    @MockBean
    private UserFeignClient userFeignClient;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        // 201/203 是 user7 的已发布（赞 5 和 0）；204 是 user7 的待审核（赞 999，不该被算进去）
        seed(201, 7, 1, 5);
        seed(202, 8, 1, 50);
        seed(203, 7, 1, 0);
        seed(204, 7, 0, 999);
    }

    private void seed(long id, long userId, int status, int like) {
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, 1, '正文', ?, ?, 0, 0, '2026-09-20 10:00:00')",
                id, userId, "标题" + id, status, like);
    }

    @Test
    @DisplayName("统计只算 status=1：user7 = 2 条 / 赞 5，待审核的 999 被排除")
    void countsOnlyPublishedContent() throws Exception {
        mockMvc.perform(get("/internal/contents/stats").param("userIds", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value("7"))
                .andExpect(jsonPath("$.data[0].contentCount").value(2))
                .andExpect(jsonPath("$.data[0].likeCount").value(5));
    }

    @Test
    @DisplayName("批量：一次请求回多个用户，各自独立聚合")
    void aggregatesPerUserInBatch() throws Exception {
        mockMvc.perform(get("/internal/contents/stats").param("userIds", "7,8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.userId == '7')].contentCount").value(2))
                .andExpect(jsonPath("$.data[?(@.userId == '8')].contentCount").value(1))
                .andExpect(jsonPath("$.data[?(@.userId == '8')].likeCount").value(50));
    }

    @Test
    @DisplayName("无内容的用户：返回 0 而不是 null / 字段缺失（前端要直接渲染数字）")
    void returnsZeroForUserWithoutContent() throws Exception {
        mockMvc.perform(get("/internal/contents/stats").param("userIds", "9999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("SQL 恰好 1 次：批量查 N 个用户也是一个 GROUP BY，不是 N 次 COUNT")
    void usesSingleGroupByQuery() throws Exception {
        sqlCount.reset();

        mockMvc.perform(get("/internal/contents/stats").param("userIds", "7,8,9999"))
                .andExpect(status().isOk());

        assertThat(sqlCount.current()).as("SQL 条数").isEqualTo(1);
    }
}
