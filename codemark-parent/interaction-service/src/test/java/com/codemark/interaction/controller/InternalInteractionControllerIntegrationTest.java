package com.codemark.interaction.controller;

import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内部接口 {@code /internal/likes/liked-content-ids} 的 HTTP 边界测试。
 *
 * <p>Seam：HTTP + H2 真表。这层最要紧的两件事：
 * ①「匿名可达」—— 内容详情是公开路径，content-service 可能以未登录身份问，
 * 如果这里按私有路径拦掉，整个详情接口会500；
 * ② List 参数在 query 里真的能被 Spring 收成数组（逗号分隔）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class InternalInteractionControllerIntegrationTest {

    private static final long USER_ID = 7L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MappingJackson2HttpMessageConverter jackson;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentLike.class);
    }

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content_like");
        insert(1L, 300L, USER_ID);
        insert(2L, 301L, USER_ID);
        insert(3L, 302L, 8L);
    }

    private void insert(long id, long contentId, long userId) {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (?, ?, ?, '2026-10-08 10:00:00')", id, contentId, userId);
    }

    @Test
    @DisplayName("只回该用户已点赞的子集，且不带任何可信头也不被拦（内部接口公开）")
    void returnsLikedSubsetAnonymously() throws Exception {
        mockMvc.perform(get("/internal/likes/liked-content-ids")
                        .param("userId", String.valueOf(USER_ID))
                        .param("contentIds", "300", "301", "302"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    @DisplayName("一个都没点过 → data 是空数组而不是 null")
    void returnsEmptyArrayWhenNoneMatched() throws Exception {
        mockMvc.perform(get("/internal/likes/liked-content-ids")
                        .param("userId", "99")
                        .param("contentIds", "300", "301"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @DisplayName("Long 序列化成字符串（雪花ID防精度丢失），与全项目口径一致")
    void serializesLongAsString() throws Exception {
        String body = mockMvc.perform(get("/internal/likes/liked-content-ids")
                        .param("userId", String.valueOf(USER_ID))
                        .param("contentIds", "300"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body).contains("\"300\"");
    }
}