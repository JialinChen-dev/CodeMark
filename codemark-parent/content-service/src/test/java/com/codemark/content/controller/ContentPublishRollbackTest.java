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

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 红灯③：事务回滚验证 —— Day12 最重要的验收。
 *
 * <p>单测（Mockito）只能证明「异常会传播」，证明不了「库真的滚回去了」。
 * 这里用 H2 真库 + 会抛异常的 bindTags 替身：bindTags 被调到 = content 插入
 * 已经发生过；请求结束后 content 表无残留 = 回滚真实生效。事务真不真滚，
 * 测试说了算，不靠祈祷。</p>
 *
 * <p>单独一个测试类：{@code @MockBean} 会替换整个上下文里的
 * {@code ContentTagRelService}，和真 bean 的契约测试分开放，互不污染
 * （Spring 会为两个上下文分别缓存）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentPublishRollbackTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private com.codemark.content.service.ContentTagRelService contentTagRelService;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("DELETE FROM tag");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (101, 'Java', 0)");
    }

    @Test
    @DisplayName("红灯③（视频路径）：bindTags 抛异常 → content 与 video_meta 必须一起回滚，零残留")
    void rollsBackContentWhenBindingFails() throws Exception {
        AtomicLong boundContentId = new AtomicLong(-1);
        doAnswer(invocation -> {
            boundContentId.set(invocation.getArgument(0)); // 能被调到 = insertContent 已执行
            throw new RuntimeException("模拟批量插入超时");
        }).when(contentTagRelService).bindTags(any(), anyList());

        // 走写入路径最长的视频：content + video_meta 两笔写在 bindTags 之前发生
        mockMvc.perform(post("/api/content/contents")
                        .header("X-User-Id", "7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"事务回滚验证","type":2,"videoUrl":"https://cdn.example.com/v.mp4",
                                 "duration":180,"tagIds":["101"]}
                                """))
                .andExpect(status().isInternalServerError());

        assertTrue(boundContentId.get() > 0, "bindTags 应在 insertContent 之后被调用，否则此测试没验到回滚");
        Long contentCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM content", Long.class);
        assertEquals(0L, contentCount, "content 插入过但 bindTags 失败 —— 必须被事务回滚，不能留脏数据");
        Long metaCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM video_meta", Long.class);
        assertEquals(0L, metaCount, "video_meta 与 content 同事务，必须一起回滚");
        List<Long> rels = jdbcTemplate.queryForList("SELECT content_id FROM content_tag_rel", Long.class);
        assertTrue(rels.isEmpty(), "rel 表同样必须零残留");
    }
}
