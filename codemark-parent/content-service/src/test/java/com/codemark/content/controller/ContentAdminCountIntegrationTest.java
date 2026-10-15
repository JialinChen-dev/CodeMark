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
 * 契约 4.3 的跨库统计端点（Spec 轴 review 抓出来的 P0）。
 *
 * <p>Seam：HTTP 接口 {@code GET /internal/contents/count-by-users}。</p>
 *
 * <h3>🔴 为什么这个测试是今天才写的</h3>
 * <p>Feign 客户端 {@code ContentFeignClient.countByUserIds} 从 Day24 就在，
 * 而被调方 {@code InternalContentController} 上<b>没有对应端点</b>。
 * 这类「只写了调用方、没写被调方」的缺口为什么全绿：</p>
 *
 * <ul>
 *   <li>{@code UserAdminServiceImpl} 里整段被 try-catch 包着
 *       （降级是有意的：content-service 抖一下不该让后台打不开），
 *       所以 Feign 404 被吞成「整列 contentCount = null」；</li>
 *   <li>而「整列 null」我专门写了一条测试接受它
 *       —— 那条测试是对的（content-service 真挂了就该这样），
 *       它<b>恰好掩盖了「它一直挂」这另一种情况</b>。</li>
 * </ul>
 *
 * <p>教训：<b>降级路径的测试不能证明降级是「偶尔」触发的</b>。
 * 要证明端点存在，必须有一条<b>不走降级</b>的测试打真 HTTP。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentAdminCountIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private UserFeignClient userFeignClient;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content");
        // user7 有三条：已发布 2、待审核 1、已下架 1 —— 后台口径要全部算进去
        seed(701, 7, 1);
        seed(702, 7, 1);
        seed(703, 7, 0);
        seed(704, 7, 2);
        seed(705, 8, 1);
    }

    private void seed(long id, long userId, int status) {
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, 1, '正文', ?, 0, 0, 0, '2026-10-10 10:00:00')",
                id, userId, "标题" + id, status);
    }

    @Test
    @DisplayName("🔴 端点存在：GET /internal/contents/count-by-users 返回 200")
    void endpointExists() throws Exception {
        mockMvc.perform(get("/internal/contents/count-by-users").param("userIds", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    /**
     * 🔴 核心用例：口径是<b>全部</b>内容，不是只有已发布。
     *
     * <p>user7 有 4 条（2 已发布 / 1 待审 / 1 已下架），返回必须是 4。
     * 写成 2 就是错用了 {@code /stats} 的口径 ——
     * 而那会让管理员以为「刷了 50 条的人只发了 2 条」，
     * 正好与后台要抓的行为相反。</p>
     */
    @Test
    @DisplayName("🔴 contentCount 数的是全部内容（含待审核与已下架）")
    void countsAllStatuses() throws Exception {
        mockMvc.perform(get("/internal/contents/count-by-users").param("userIds", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(7))
                .andExpect(jsonPath("$.data[0].contentCount").value(4));
    }

    /**
     * ⚠️ 与 {@code /stats} 的<b>关键区别</b>：没有内容的用户<b>不出现</b>在结果里。
     *
     * <p>而 {@code /stats} 是返回 {@code contentCount: 0} 的行。两种约定都对，
     * 但混用会让调用方错补或漏补：</p>
     * <ul>
     *   <li>若这里返回 0 行而调用方按「在结果里」处理 → 用户消失；</li>
     *   <li>若调用方按「不在结果里 = 0」处理，而这里改成返回 0 值行
     *       → {@code getOrDefault} 仍拿得到，但「异常响应」和「真的 0 条」
     *       变得不可区分（这正是今天上午修的 {@code contentCount} null 问题）。</li>
     * </ul>
     */
    @Test
    @DisplayName("🔴 无内容的用户不出现在结果里（与 /stats 返回 0 值行刻意不同）")
    void userWithoutContentIsAbsent() throws Exception {
        mockMvc.perform(get("/internal/contents/count-by-users").param("userIds", "7,9999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].userId").value(7));
    }

    @Test
    @DisplayName("批量：一次请求回多个用户，各自独立聚合")
    void batchReturnsSeveralUsers() throws Exception {
        mockMvc.perform(get("/internal/contents/count-by-users").param("userIds", "7,8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].contentCount").value(4))
                .andExpect(jsonPath("$.data[1].contentCount").value(1));
    }
}
