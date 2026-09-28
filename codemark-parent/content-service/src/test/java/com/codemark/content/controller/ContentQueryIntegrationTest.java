package com.codemark.content.controller;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
import com.codemark.content.support.SqlCountInterceptor;
import com.codemark.content.support.SqlCountTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 列表 + 详情接口的契约集成测试（api.md 2.1/2.2/2.3 + Day13 六条验收红灯）。
 *
 * <p>Seam：HTTP 接口。H2 真库 + MockMvc + MockBean 的 UserFeignClient
 * （作者数据源是跨服务的，mock 它才能断言「恰好调用 1 次」——红灯③的远程调用计数）。</p>
 *
 * <p>种子数据（id 递增 = 时间递增）：
 * 201 图文已发布(user7, 赞5/览100, 标签101,102)、202 图文已发布(user8, 赞50/览50, 标签101)、
 * 203 视频已发布(user7, 赞0/览10, 标签103)、204 图文待审核(user7)、205 图文已发布(user7, 无标签)。
 * hot 加权分：202=200 > 201=115 > 203=10 > 205=0。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SqlCountTestConfig.class)
class ContentQueryIntegrationTest {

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
        jdbcTemplate.update("DELETE FROM tag");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (101, 'Java', 0)");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (102, '前端', 1)");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (103, '数据库', 2)");
        seedContent(201, 7, 1, "图文甲", 5, 100);
        seedContent(202, 8, 1, "图文乙", 50, 50);
        seedContent(203, 7, 2, "视频丙", 0, 10);
        seedContent(204, 7, 1, "待审核丁", 0, 0);
        jdbcTemplate.update("UPDATE content SET status = 0 WHERE id = 204");
        seedContent(205, 7, 1, "无标签戊", 0, 0);
        // 206 是红灯⑤的专用种子行：status=0（列表天然排除，不动公开列表的 total），
        // 其他用例绝不访问它，保证「精确 +20」不被前序用例的异步自增污染
        // （异步副作用落库时机不可控，共享行会 flaky）。作者身份在并发请求里带。
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                + "like_count, view_count, comment_count, created_at) "
                + "VALUES (206, 7, '并发专用', 1, '正文并发专用', 0, 0, 1000, 0, '2026-09-20 10:00:00')");
        jdbcTemplate.update("INSERT INTO content_tag_rel (id, content_id, tag_id) VALUES (1, 201, 101)");
        jdbcTemplate.update("INSERT INTO content_tag_rel (id, content_id, tag_id) VALUES (2, 201, 102)");
        jdbcTemplate.update("INSERT INTO content_tag_rel (id, content_id, tag_id) VALUES (3, 202, 101)");
        jdbcTemplate.update("INSERT INTO content_tag_rel (id, content_id, tag_id) VALUES (4, 203, 103)");
        jdbcTemplate.update("INSERT INTO video_meta (id, content_id, video_url, duration, resolution, file_size) "
                + "VALUES (1, 203, '/media/video/v.mp4', 180, '1080p', 1048576)");

        UserBriefVO u7 = new UserBriefVO();
        u7.setId(7L);
        u7.setNickname("阿七");
        u7.setAvatar("http://a/7.png");
        UserBriefVO u8 = new UserBriefVO();
        u8.setId(8L);
        u8.setNickname("小八");
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(u7, u8)));
    }

    private void seedContent(long id, long userId, int type, String title, int like, int view) {
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, 1, ?, ?, 0, '2026-09-20 10:00:00')",
                id, userId, title, type, "正文" + title, like, view);
    }

    // ---------- 列表：契约形状 + 红灯① ----------

    @Test
    @DisplayName("列表：200，id DESC 排序，author/tags 内联，PageVO 字段齐全（page 而非 current）")
    void listsBriefsWithAuthorAndTags() throws Exception {
        mockMvc.perform(get("/api/content/contents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.pages").value(1))
                .andExpect(jsonPath("$.data.records.length()").value(4))
                .andExpect(jsonPath("$.data.records[0].id").value("205"))
                .andExpect(jsonPath("$.data.records[0].id").isString())
                .andExpect(jsonPath("$.data.records[0].author.nickname").value("阿七"))
                .andExpect(jsonPath("$.data.records[0].tags.length()").value(0))
                .andExpect(jsonPath("$.data.records[1].id").value("203"))
                .andExpect(jsonPath("$.data.records[1].tags[0].tagName").value("数据库"))
                .andExpect(jsonPath("$.data.records[3].tags.length()").value(2))
                .andExpect(jsonPath("$.data.records[3].tags[1].tagName").value("前端"));
    }

    @Test
    @DisplayName("红灯①：列表任何元素都不含 contentText（大字段只属于详情读模型）")
    void excludesContentTextFromList() throws Exception {
        mockMvc.perform(get("/api/content/contents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].contentText").doesNotExist())
                .andExpect(jsonPath("$.data.records[1].contentText").doesNotExist())
                .andExpect(jsonPath("$.data.records[3].contentText").doesNotExist());
    }

    @Test
    @DisplayName("列表：只回 status=1（待审核的 204 不出现在公开列表）")
    void hidesPendingContent() throws Exception {
        mockMvc.perform(get("/api/content/contents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4));
        Long pending = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM content WHERE id = 204 AND status = 0", Long.class);
        assertThat(pending).isEqualTo(1);
    }

    @Test
    @DisplayName("列表：type / tagId 筛选；tagId 不存在 → 200 + 空列表（筛选≠引用，不抛 2008）")
    void filtersByTypeAndTag() throws Exception {
        mockMvc.perform(get("/api/content/contents").param("type", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value("203"));

        mockMvc.perform(get("/api/content/contents").param("tagId", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        mockMvc.perform(get("/api/content/contents").param("tagId", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records.length()").value(0));
    }

    @Test
    @DisplayName("sort=hot：按 like*3+view 加权排序（202=200 > 201=115 > 203=10 > 205=0）")
    void sortsByHotWeight() throws Exception {
        mockMvc.perform(get("/api/content/contents").param("sort", "hot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].id").value("202"))
                .andExpect(jsonPath("$.data.records[1].id").value("201"))
                .andExpect(jsonPath("$.data.records[2].id").value("203"))
                .andExpect(jsonPath("$.data.records[3].id").value("205"));
    }

    // ---------- 红灯②：参数归一化 + total 真实 ----------

    @Test
    @DisplayName("红灯②：page=abc&size=0 → 200，按 1/10 处理，total 始终真实")
    void normalizesInvalidPageAndSize() throws Exception {
        mockMvc.perform(get("/api/content/contents").param("page", "abc").param("size", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.total").value(4));
    }

    @Test
    @DisplayName("红灯②：size=999 → 截断 50，total 不受影响")
    void truncatesSizeAboveMax() throws Exception {
        mockMvc.perform(get("/api/content/contents").param("size", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(50))
                .andExpect(jsonPath("$.data.total").value(4));
    }

    @Test
    @DisplayName("契约 0.6：页码越界 → 空 records + 真实 total（不报错，前端判「到底了」）")
    void returnsEmptyRecordsForOutOfRangePage() throws Exception {
        mockMvc.perform(get("/api/content/contents").param("page", "99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records.length()").value(0))
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.page").value(99));
    }

    // ---------- 红灯③：N+1 防回潮 ----------

    @Test
    @DisplayName("红灯③：一次列表请求 = SQL ≤ 3 + 批量 Feign 恰好 1 次（合计 ≤ 4）")
    void capsQueryCountPerListRequest() throws Exception {
        sqlCount.reset();
        Mockito.clearInvocations(userFeignClient);

        mockMvc.perform(get("/api/content/contents")).andExpect(status().isOk());

        long sqlCalls = sqlCount.current();
        verify(userFeignClient, times(1)).getBriefs(anyList());
        assertThat(sqlCalls).as("SQL 条数（含分页自动 COUNT）").isLessThanOrEqualTo(3);
    }

    // ---------- 红灯⑥：降级 ----------

    @Test
    @DisplayName("红灯⑥：user-service 挂掉 → 列表仍 200，作者用占位昵称")
    void degradesWhenUserServiceDown() throws Exception {
        when(userFeignClient.getBriefs(anyList())).thenThrow(new RuntimeException("connect timeout"));

        mockMvc.perform(get("/api/content/contents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.records[0].author.nickname").value("已注销用户"))
                .andExpect(jsonPath("$.data.records[0].author.avatar").doesNotExist());
    }

    @Test
    @DisplayName("红灯⑥（详情）：user-service 挂掉 → 详情仍 200，author 占位")
    void degradesDetailWhenUserServiceDown() throws Exception {
        when(userFeignClient.getBriefs(anyList())).thenThrow(new RuntimeException("connect timeout"));

        mockMvc.perform(get("/api/content/contents/201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value("201"))
                .andExpect(jsonPath("$.data.author.nickname").value("已注销用户"))
                .andExpect(jsonPath("$.data.contentText").value("正文图文甲"));
    }

    // ---------- 详情：红灯④ ----------

    @Test
    @DisplayName("红灯④：不存在的 id → 404 / 2001")
    void returnsNotFoundForMissingContent() throws Exception {
        mockMvc.perform(get("/api/content/contents/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2001));
    }

    @Test
    @DisplayName("红灯④：未登录看待审核内容 → 403 / 2002（不是 401）")
    void forbidsAnonymousOnPending() throws Exception {
        mockMvc.perform(get("/api/content/contents/204"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2002));
    }

    @Test
    @DisplayName("红灯④：登录的其他用户看待审核内容 → 403 / 2002")
    void forbidsOtherUserOnPending() throws Exception {
        mockMvc.perform(get("/api/content/contents/204").header("X-User-Id", "8"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2002));
    }

    @Test
    @DisplayName("红灯④：作者本人看待审核内容 → 200，contentText 在（详情才查大字段）")
    void allowsAuthorOnPending() throws Exception {
        mockMvc.perform(get("/api/content/contents/204").header("X-User-Id", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value("204"))
                .andExpect(jsonPath("$.data.contentText").value("正文待审核丁"))
                .andExpect(jsonPath("$.data.liked").value(false))
                .andExpect(jsonPath("$.data.authorFollowed").value(false));
    }

    @Test
    @DisplayName("红灯④：管理员看待审核内容 → 200（token 角色提示值，MVP 口径）")
    void allowsAdminOnPending() throws Exception {
        mockMvc.perform(get("/api/content/contents/204")
                        .header("X-User-Id", "9").header("X-User-Roles", "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("详情：已发布内容未登录可看，图文 video=null")
    void showsPublishedContentAnonymously() throws Exception {
        mockMvc.perform(get("/api/content/contents/201"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("201"))
                .andExpect(jsonPath("$.data.contentText").value("正文图文甲"))
                .andExpect(jsonPath("$.data.video").doesNotExist())
                .andExpect(jsonPath("$.data.author.nickname").value("阿七"))
                .andExpect(jsonPath("$.data.tags.length()").value(2));
    }

    @Test
    @DisplayName("详情：type=2 才有 video 对象（videoUrl/duration/resolution/fileSize）")
    void assemblesVideoObjectForVideoContent() throws Exception {
        mockMvc.perform(get("/api/content/contents/203"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.video.videoUrl").value("/media/video/v.mp4"))
                .andExpect(jsonPath("$.data.video.duration").value(180))
                .andExpect(jsonPath("$.data.video.resolution").value("1080p"))
                .andExpect(jsonPath("$.data.video.fileSize").value(1048576));
    }

    // ---------- 红灯⑤：浏览量原子自增 ----------

    @Test
    @DisplayName("红灯⑤：20 线程并发刷同一条详情 → view_count 精确 +20（原子自增）")
    void incrementsViewCountAtomically() throws Exception {
        int threads = 20;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                start.await();
                // 206 是待审核内容：带作者身份才可见（并发场景连鉴权一起压）
                mockMvc.perform(get("/api/content/contents/206").header("X-User-Id", "7"))
                        .andExpect(status().isOk());
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        // 自增是异步副作用：轮询直到全部落库。种子 1000 → 精确 1020；
        // 若实现是读改写覆盖，并发下必有丢失，最终值 < 1020（红灯成立）
        long deadline = System.currentTimeMillis() + 10_000;
        int viewCount = 0;
        while (System.currentTimeMillis() < deadline) {
            Integer v = jdbcTemplate.queryForObject(
                    "SELECT view_count FROM content WHERE id = 206", Integer.class);
            viewCount = v == null ? 0 : v;
            if (viewCount >= 1000 + threads) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(viewCount).as("并发 20 次详情访问后").isEqualTo(1020);
    }
}
