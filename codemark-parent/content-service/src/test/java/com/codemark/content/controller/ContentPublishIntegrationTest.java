package com.codemark.content.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 发布接口的契约集成测试（api.md 2.5 + Day12 验收红灯 ①②④）。
 *
 * <p>走 MockMvc + H2（MySQL 模式）真库：单测里验不了的东西在这里验 ——
 * {@code @Valid} 的 400、雪花 ID 生成与 Long→String 序列化、拦截器鉴权、
 * 数据真的落进了哪张表。带 {@code X-User-Id} 头模拟「网关已验签」的请求。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentPublishIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("DELETE FROM tag");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (101, 'Java', 0)");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (102, '前端', 1)");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (103, '数据库', 2)");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (104, '算法', 3)");
    }

    private long contentCount() {
        Long n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM content", Long.class);
        return n == null ? 0 : n;
    }

    @Test
    @DisplayName("发布成功：200 + {id 字符串, status=0}，content 与 rel 双双落库")
    void publishesAndPersists() throws Exception {
        mockMvc.perform(post("/api/content/contents")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"我的第一篇图文","type":1,"contentText":"正文","tagIds":["101","102"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(0))
                .andExpect(jsonPath("$.data.id").isNotEmpty());

        assertThat(contentCount()).isEqualTo(1);
        Long relCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM content_tag_rel", Long.class);
        assertThat(relCount).isEqualTo(2);
        Integer status = jdbcTemplate.queryForObject("SELECT status FROM content WHERE user_id = 7", Integer.class);
        assertThat(status).isZero();
    }

    @Test
    @DisplayName("红灯①：不传 title → @Valid 拦下，400 + 字段级文案")
    void rejectsMissingTitle() throws Exception {
        mockMvc.perform(post("/api/content/contents")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":1,"contentText":"没有标题"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        assertThat(contentCount()).isZero();
    }

    @Test
    @DisplayName("红灯②：tagId 不存在 → 404/2008，content 表无新行（校验在写之前）")
    void rejectsUnknownTagWithoutWriting() throws Exception {
        mockMvc.perform(post("/api/content/contents")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"带坏标签","type":1,"tagIds":["101","999"]}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2008));

        assertThat(contentCount()).isZero();
    }

    @Test
    @DisplayName("红灯④：请求体偷塞 status:1 → 响应仍是 status:0（DTO 白名单：无通道可放）")
    void ignoresInjectedStatusField() throws Exception {
        mockMvc.perform(post("/api/content/contents")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"越权注入","type":1,"status":1,"viewCount":99999,"tagIds":["101"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value(0));

        Integer status = jdbcTemplate.queryForObject("SELECT status FROM content", Integer.class);
        assertThat(status).isZero();
        Integer viewCount = jdbcTemplate.queryForObject("SELECT view_count FROM content", Integer.class);
        assertThat(viewCount).isZero();
    }
}
