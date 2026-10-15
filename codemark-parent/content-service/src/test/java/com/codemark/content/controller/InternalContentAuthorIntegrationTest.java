package com.codemark.content.controller;

import com.codemark.common.feign.UserFeignClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内部端点 {@code GET /internal/contents/{id}/author}（Day27）。
 *
 * <p>Seam：HTTP 接口本身。</p>
 *
 * <h3>🔴 为什么这条测试是补这个 bug 时才写的</h3>
 * <p>它<b>不存在</b>，而 interaction-service 需要它 ——
 * {@code ContentCommentController.resolveContentAuthor} 与
 * {@code ContentCommentServiceImpl.resolveContentAuthor} 都在问「这条内容的作者是谁」。</p>
 *
 * <p>当时能用的是 {@code /internal/contents/stats}，它<b>签名恰好兼容</b>
 * （都是 {@code Long} 参数、返回带 {@code userId} 的 VO），
 * 于是被当成了「按 contentId 查作者」。而它的真实口径是
 * <b>「按 userIds 查这些用户各有多少已发布内容」</b>，
 * 返回的 {@code userId} 是<b>入参回显</b>。</p>
 *
 * <p><b>后果</b>：把 contentId 当成了作者 id 返回。而 contentId 与真实 userId
 * 都是 19 位雪花 id，<b>数值上永远不相等</b> →
 * 「内容作者也能删自己评论区的评论」这条权限<b>恒为 false</b>。</p>
 *
 * <h3>⚠️ 它为什么能一直藏着（本题最值得记的一点）</h3>
 * <p>因为<b>两处都在正确地处理「拿不到作者」</b>：</p>
 * <ul>
 *   <li>调用侧把整个查询包在 try-catch 里，失败返回 {@code null}；</li>
 *   <li>Service 侧「contentAuthor 为 null 必须判 false」——这是<b>对的</b>，
 *       「用 null 冒充作者」确实是洞。</li>
 * </ul>
 * <p>于是<b>没有任何一层会报错</b>，只是那条权限从来没生效过。</p>
 *
 * <p><b>可复用的判据</b>：<b>正确处理异常输入的代码，会把「输入本身就是错的」这件事盖住。</b>
 * 两处防御各自都正确，组合起来却让一个从未发生过的调用路径显得正常。
 * 排查这类问题时，要专门去找「这个值第一次是从哪来的」。</p>
 *
 * <p><b>另一个判据</b>：<b>参数类型相同不代表口径相同</b>。
 * 引入跨服务查询时要问的是「这个端点的<b>语义</b>是我要的吗」，
 * 而不是「有没有一个签名能编译通过的端点」。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class InternalContentAuthorIntegrationTest {

    private static final long CONTENT_ID = 8801L;
    private static final long AUTHOR_ID = 7001L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private UserFeignClient userFeignClient;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content");
        seed(CONTENT_ID, AUTHOR_ID, 1);
    }

    /**
     * 列名照 {@code schema.sql}：类型列叫 {@code type}（不是 {@code content_type}），
     * 且 {@code comment_count} 是 NOT NULL —— 漏列会直接 SQL 报错，
     * 而报错信息指向测试而不是「字段名写错了」，很难一眼看出。
     */
    private void seed(long id, long userId, int status) {
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, 1, '正文', ?, 0, 0, 0, '2026-10-12 10:00:00')",
                id, userId, "标题" + id, status);
    }

    @Test
    @DisplayName("🔴 端点存在：GET /internal/contents/{id}/author 返回真实作者 id")
    void authorEndpointExistsAndReturnsRealAuthor() throws Exception {
        mockMvc.perform(get("/internal/contents/{id}/author", CONTENT_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                // ⚠️ 断「真值」而不是「非空」：返回 contentId 自己也能通过非空断言
                .andExpect(jsonPath("$.data").value(String.valueOf(AUTHOR_ID)));
    }

    @Test
    @DisplayName("作者 id ≠ contentId —— 这正是旧 bug 的形态（拿 contentId 冒充作者）")
    void authorIsNotTheContentIdItself() throws Exception {
        mockMvc.perform(get("/internal/contents/{id}/author", CONTENT_ID))
                .andExpect(status().isOk())
                // contentId 与作者 id 都是 19 位雪花 id，数值上必须能区分开，
                // 否则「拿 contentId 冒充作者」这个 bug 可以蒙混过关
                .andExpect(jsonPath("$.data").value(String.valueOf(AUTHOR_ID)))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.not(
                        String.valueOf(CONTENT_ID))));
    }

    @Test
    @DisplayName("内容不存在返回 200 + data=null，不抛 2001")
    void missingContentReturnsNullNotError() throws Exception {
        // 「不存在」是答案不是错误，由调用方决定怎么处理 ——
        // 抛异常会让调用方的 try-catch 把「内容不存在」与「服务挂了」压成同一个结果
        mockMvc.perform(get("/internal/contents/{id}/author", 999999L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    @DisplayName("待审核内容也能查到作者 —— 清理评论区的权利不该随内容状态消失")
    void pendingContentStillHasAuthor() throws Exception {
        long pendingId = 8802L;
        seed(pendingId, AUTHOR_ID, 0);

        mockMvc.perform(get("/internal/contents/{id}/author", pendingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(String.valueOf(AUTHOR_ID)));
    }
}
