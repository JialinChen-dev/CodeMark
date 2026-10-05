package com.codemark.interaction.controller;

import com.codemark.common.feign.ContentFeignClient;
import com.codemark.common.result.Result;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import com.codemark.interaction.entity.ContentLike;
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

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private ContentFeignClient contentFeignClient;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentLike.class);
    }

    @BeforeEach
    void clean() {
        jdbcTemplate.update("DELETE FROM content_like");
    }

    @Test
    @DisplayName("契约 3.1：首次点赞 → liked=true，计数来自服务端")
    void likeReturnsLatestCount() throws Exception {
        when(contentFeignClient.addLikeCount(eq(CONTENT_ID), anyInt())).thenReturn(Result.success(1));

        mockMvc.perform(post("/api/interaction/likes/{id}", CONTENT_ID)
                        .with(trustedUserHeader()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(1));

        verify(contentFeignClient).addLikeCount(CONTENT_ID, 1);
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
        verify(contentFeignClient, never()).addLikeCount(anyLong(), anyInt());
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
        verify(contentFeignClient, never()).addLikeCount(anyLong(), anyInt());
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
        when(contentFeignClient.addLikeCount(eq(CONTENT_ID), anyInt()))
                .thenReturn(Result.fail(com.codemark.common.exception.ErrorCode.CONTENT_NOT_FOUND));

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
}