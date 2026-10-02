package com.codemark.content.controller;

import com.codemark.common.auth.AuthHeaders;
import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 契约 1.9「我的内容列表」的集成测试（api.md 1.9）。
 *
 * <p>Seam：HTTP {@code GET /api/user/contents}。H2 真库 + MockMvc，
 * 身份靠 {@code X-User-Id} 头注入（服务内拦截器负责还原，与生产链路一致 ——
 * 这里刻意<b>不</b>用 {@code addFilters=false}，否则匿名分支根本测不到）。</p>
 *
 * <h3>种子数据的设计意图</h3>
 * <pre>
 *   user7: 301 已发布 / 302 待审核 / 303 已下架
 *   user8: 304 已发布 / 305 待审核        ← 305 是「越权检测」的关键行
 * </pre>
 * <p>user8 必须同时有已发布和待审核，否则「看别人时强制 status=1」这条规则
 * 测不出来：全是已发布的话，实现错了也碰巧返回一样的结果。</p>
 *
 * <h3>为什么断言 total 而不只断言 records</h3>
 * <p>越权拦截有两种错法，只断言 records 能抓住第一种、抓不住第二种：</p>
 * <ol>
 *   <li><b>把请求 status 直接传进 SQL</b>：{@code ?userId=8&status=0} 会查到 305，
 *       records 里出现别人的待审核稿 —— 断言 records 能抓。</li>
 *   <li><b>先查全部再在内存里过滤</b>：records 是对的，但 {@code total} 仍是
 *       过滤前的数（2），前端算出的页数是错的、翻到第 2 页是空的 ——
 *       <b>只有断言 total 才能抓</b>。它不报错，只是数字对不上，是最隐蔽的一种。</li>
 * </ol>
 * <p>所以每条看别人的用例都同时断言 total 和 records。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SqlCountTestConfig.class)
class MineContentsIntegrationTest {

    private static final long ME = 7L;
    private static final long OTHER = 8L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlCountInterceptor sqlCount;

    @MockBean
    private com.codemark.common.feign.UserFeignClient userFeignClient;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        seed(301, ME, 1);
        seed(302, ME, 0);
        seed(303, ME, 2);
        seed(304, OTHER, 1);
        seed(305, OTHER, 0);

        UserBriefVO me = new UserBriefVO();
        me.setId(ME);
        me.setNickname("阿七");
        UserBriefVO other = new UserBriefVO();
        other.setId(OTHER);
        other.setNickname("小八");
        when(userFeignClient.getBriefs(anyList())).thenReturn(Result.success(List.of(me, other)));
    }

    // ---------- 看自己 ----------

    @Test
    @DisplayName("看自己且不传 status → 返回全部状态（含待审核与已下架）")
    void ownContentsIncludeEveryStatus() throws Exception {
        mockMvc.perform(get("/api/user/contents").header(AuthHeaders.X_USER_ID, ME))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records.length()").value(3))
                .andExpect(jsonPath("$.data.records[?(@.id == '302')]").exists());
    }

    @Test
    @DisplayName("看自己且 status=0 → 只剩待审核")
    void ownContentsCanFilterByStatus() throws Exception {
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("status", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value("302"));
    }

    // ---------- 看别人：越权规则的检测核心 ----------

    @Test
    @DisplayName("看别人时 status 被强制为 1：请求 status=0 也拿不到别人的待审核稿")
    void othersContentsForcePublishedEvenWhenStatusRequested() throws Exception {
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("userId", String.valueOf(OTHER))
                        .param("status", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value("304"))
                .andExpect(jsonPath("$.data.records[0].status").value(1));
    }

    @Test
    @DisplayName("匿名看别人的公开主页 → 只有已发布，不要求登录")
    void anonymousCanBrowseOthersPublished() throws Exception {
        mockMvc.perform(get("/api/user/contents").param("userId", String.valueOf(OTHER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value("304"));
    }

    @Test
    @DisplayName("匿名且不传 userId → 401（没有「我的」可言，不是返回空列表）")
    void anonymousWithoutUserIdIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/user/contents"))
                .andExpect(status().isUnauthorized());
    }

    // ---------- 参数校验 ----------

    @Test
    @DisplayName("userId 非数字 → 400（当未传会静默变成「看我自己的」）")
    void nonNumericUserIdIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("userId", "abc"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("status 越界 → 400（它是封闭枚举，不是开放字典）")
    void outOfRangeStatusIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("status", "3"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("看别人时 status 越界仍是 400（「被忽略」不等于「不校验」）")
    void outOfRangeStatusIsRejectedEvenWhenViewingOthers() throws Exception {
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("userId", String.valueOf(OTHER))
                        .param("status", "3"))
                .andExpect(status().isBadRequest());
    }

    // ---------- N+1 防回潮 ----------

    @Test
    @DisplayName("SQL 条数与页大小无关：size 从 1 到 20 次数不变")
    void queryCountIsIndependentOfPageSize() throws Exception {
        sqlCount.reset();
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("size", "1"))
                .andExpect(status().isOk());
        long withOne = sqlCount.current();

        sqlCount.reset();
        mockMvc.perform(get("/api/user/contents")
                        .header(AuthHeaders.X_USER_ID, ME)
                        .param("size", "20"))
                .andExpect(status().isOk());
        long withTwenty = sqlCount.current();

        // 先钉住「真的查了库」再比次数：接口 404 时两边都是 0，光比相等会假绿
        assertThat(withOne).isPositive();
        assertThat(withOne).isEqualTo(withTwenty)
                .as("页大小变了 SQL 条数也变 = 有查询进了循环（N+1 回潮）");
    }

    private void seed(long id, long userId, int status) {
        String label = switch (status) {
            case 0 -> "待审核";
            case 1 -> "已发布";
            default -> "已下架";
        };
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, 1, ?, ?, 0, 0, 0, '2026-09-20 10:00:00')",
                id, userId, label + id, "正文" + id, status);
    }
}
