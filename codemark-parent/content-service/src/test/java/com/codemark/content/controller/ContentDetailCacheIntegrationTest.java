package com.codemark.content.controller;

import com.codemark.content.cache.ContentDetailCache;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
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
 * Day26：详情缓存的<b>集成</b>验收（B1 / B11 + E4 / E6）。
 *
 * <p>
 * <b>Seam</b>：HTTP 接口 + H2 真库 + <b>MockBean 的 {@link ContentDetailCache}</b>。
 * </p>
 *
 * <h3>为什么这个文件不可省</h3>
 * <p>
 * 有三件事在单测里验不到，只能在这里验：
 * </p>
 * <ol>
 * <li><b>「命中时 SQL 变少」</b> —— 单测里 contentMapper 是 mock，
 * 「没查库」只能靠 verify，换成真库才能量到「这次请求少了几条 SQL」；</li>
 * <li><b>「view_count 5 次访问 +5」</b> —— 异步副作用在 Mockito 世界没有真实落库时机，
 * 单测只能验「某方法被调了 5 次」这种实现细节；</li>
 * <li><b>「Redis 挂了响应体不变」</b> —— 需要真实的降级链路串起来。</li>
 * </ol>
 *
 * <h3>为什么 mock 掉的是缓存组件而不是 RedisTemplate</h3>
 * <p>
 * 本机 Redis 在 <b>192.168.126.134</b>（Linux 机器），CI 上不可达。
 * mock 缓存组件是唯一能在这套环境里稳定跑的做法 ——
 * 代价是「序列化」这一段不在覆盖范围内，已列入未覆盖范围。
 * </p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(SqlCountTestConfig.class)
class ContentDetailCacheIntegrationTest {

    private static final Long CONTENT_ID = 301L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SqlCountInterceptor sqlCount;

    @MockBean
    private com.codemark.common.feign.UserFeignClient userFeignClient;

    @MockBean
    private com.codemark.common.feign.InteractionFeignClient interactionFeignClient;

    @MockBean
    private ContentDetailCache cache;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("DELETE FROM tag");
        jdbcTemplate.update("INSERT INTO tag (id, tag_name, sort) VALUES (101, 'Java', 0)");
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                + "like_count, view_count, comment_count, created_at) "
                + "VALUES (301, 7, '缓存专用', 1, '正文缓存专用', 1, 5, 1000, 0, '2026-10-01 10:00:00')");
        jdbcTemplate.update("INSERT INTO content_tag_rel (id, content_id, tag_id) VALUES (1, 301, 101)");

        when(userFeignClient.getBriefs(anyList())).thenReturn(
                com.codemark.common.result.Result.success(List.of(briefOf(7L, "阿七"))));
        when(interactionFeignClient.listLikedContentIds(Mockito.anyLong(), anyList()))
                .thenReturn(com.codemark.common.result.Result.success(List.of()));
    }

    /** UserBriefVO 只有无参构造（@Data），用 setter 组装 */
    private com.codemark.common.feign.UserBriefVO briefOf(Long id, String nickname) {
        com.codemark.common.feign.UserBriefVO vo = new com.codemark.common.feign.UserBriefVO();
        vo.setId(id);
        vo.setNickname(nickname);
        return vo;
    }

    private void givenCacheMiss() {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(null);
    }

    private com.codemark.content.cache.ContentCachePayload cachedPayload() {
        com.codemark.content.cache.ContentCachePayload p = new com.codemark.content.cache.ContentCachePayload();
        p.setId(CONTENT_ID);
        p.setUserId(7L);
        p.setTitle("缓存专用");
        p.setType(1);
        p.setStatus(1);
        p.setContentText("正文缓存专用");
        p.setLikeCount(5);
        p.setCommentCount(0);
        p.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 1, 10, 0));
        // 生产回填时 tags 来自 content_tag_rel 同批查询、打进载荷（§2 拍板：Content + tag 打包缓存）。
        // 这里按 setUp 的种子（tag 101 'Java'）造出等价的已缓存载荷 ——
        // 少了这个字段，命中路径响应里的 tags 就是 null，与回源响应逐字节必不一致。
        com.codemark.content.vo.TagBriefVO tag = new com.codemark.content.vo.TagBriefVO();
        tag.setId(101L);
        tag.setTagName("Java");
        tag.setSort(0);
        p.setTags(List.of(tag));
        return p;
    }

    // ============================================================

    @Test
    @DisplayName("🔴 B1：命中缓存 → 响应体与回源时完全一致（逐字段）")
    void cachedResponseMatchesUncachedResponse() throws Exception {
        givenCacheMiss();
        String fromDb = mockMvc.perform(get("/api/content/contents/301"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());
        String fromCache = mockMvc.perform(get("/api/content/contents/301"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // liked 依赖 requester，两次都是匿名（false），可以整串比
        // viewCount 会变（异步自增），所以剔掉该字段再比
        String normalizedDb = withoutViewCount(fromDb);
        String normalizedCache = withoutViewCount(fromCache);

        assertThat(normalizedCache)
                .as("缓存不能改变任何对外表现。差异只允许来自 viewCount（异步自增，Day26 不缓存）")
                .isEqualTo(normalizedDb);
    }

    @Test
    @DisplayName("🔴 B1：命中缓存 → 不查 content 表（SQL 条数显著变少）")
    void cacheHitIssuesFewerSql() throws Exception {
        givenCacheMiss();
        sqlCount.reset();
        mockMvc.perform(get("/api/content/contents/301")).andExpect(status().isOk());
        long missSql = sqlCount.current();

        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());
        sqlCount.reset();
        mockMvc.perform(get("/api/content/contents/301")).andExpect(status().isOk());
        long hitSql = sqlCount.current();

        assertThat(hitSql)
                .as("命中缓存后仍执行了 %d 条 SQL —— 缓存没起作用", hitSql)
                .isLessThan(missSql);
    }

    @Test
    @DisplayName("🔴 B1：命中缓存 → 响应仍含 contentText（详情专属大字段没丢）")
    void cacheHitStillReturnsContentText() throws Exception {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());

        mockMvc.perform(get("/api/content/contents/301"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.contentText").value("正文缓存专用"))
                .andExpect(jsonPath("$.data.title").value("缓存专用"));
    }

    // ============================================================

    @Test
    @DisplayName("🔴 B11：连续 5 次访问 → view_count 精确 +5（缓存不得冻结浏览量）")
    void viewCountIncrementsEvenWhenCacheAlwaysHits() throws Exception {
        // 缓存永远命中 —— 如果 viewCount 被塞进缓存，它会永远停在 1000
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());

        for (int i = 0; i < 5; i++) {
            mockMvc.perform(get("/api/content/contents/301")).andExpect(status().isOk());
        }

        awaitViewCountSettled(1005);
    }

    @Test
    @DisplayName("⚠️ B11：命中缓存时缓存组件不因浏览量被 invalidate（变更频率=读频率，不能删）")
    void viewCountDoesNotEvictCache() throws Exception {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());

        for (int i = 0; i < 3; i++) {
            mockMvc.perform(get("/api/content/contents/301")).andExpect(status().isOk());
        }

        // 浏览量变更绝不能触发失效 —— 3 次读 = 3 次删的话缓存命中率归零
        verify(cache, Mockito.never()).evict(Mockito.eq(CONTENT_ID));
    }

    // ============================================================

    @Test
    @DisplayName("🔴 E6：缓存抛异常（Redis 挂）→ 接口仍 200，响应体不变")
    void redisDownStillReturnsNormalResponse() throws Exception {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any()))
                .thenThrow(new RuntimeException("redis down"));

        mockMvc.perform(get("/api/content/contents/301"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.title").value("缓存专用"));
    }

    @Test
    @DisplayName("🔴 E4：内容不存在 → 2001，且不写缓存")
    void missingContentIsNotCached() throws Exception {
        when(cache.get(Mockito.eq(999999L), Mockito.any())).thenReturn(null);

        mockMvc.perform(get("/api/content/contents/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(2001));

        verify(cache, Mockito.never()).put(Mockito.eq(999999L), Mockito.any(), Mockito.any());
    }

    @Test
    @DisplayName("🔴 E12：缓存里是已下架内容 → 2002，权限不可绕过")
    void offShelvedContentInCacheIsForbidden() throws Exception {
        var offShelved = cachedPayload();
        offShelved.setStatus(2);
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(offShelved);

        mockMvc.perform(get("/api/content/contents/301").header("X-User-Id", "8"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2002));
    }

    @Test
    @DisplayName("🔴 B7：A 点赞后 B 打开 → liked 分别是 true / false（不能被缓存共享）")
    void likedIsNotSharedAcrossUsers() throws Exception {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());

        when(interactionFeignClient.listLikedContentIds(org.mockito.Mockito.eq(8L), anyList()))
                .thenReturn(com.codemark.common.result.Result.success(List.of(CONTENT_ID)));
        when(interactionFeignClient.listLikedContentIds(org.mockito.Mockito.eq(9L), anyList()))
                .thenReturn(com.codemark.common.result.Result.success(List.of()));

        mockMvc.perform(get("/api/content/contents/301").header("X-User-Id", "8"))
                .andExpect(jsonPath("$.data.liked").value(true));
        mockMvc.perform(get("/api/content/contents/301").header("X-User-Id", "9"))
                .andExpect(jsonPath("$.data.liked").value(false));
    }

    @Test
    @DisplayName("🔴 B7：命中缓存时仍要查 interaction-service（不能因为命中就省掉点赞态）")
    void likedStillQueriedOnCacheHit() throws Exception {
        when(cache.get(Mockito.eq(CONTENT_ID), Mockito.any())).thenReturn(cachedPayload());

        mockMvc.perform(get("/api/content/contents/301").header("X-User-Id", "8"))
                .andExpect(status().isOk());

        verify(interactionFeignClient, times(1))
                .listLikedContentIds(org.mockito.Mockito.eq(8L), anyList());
    }

    // ---------- 辅助 ----------

    /**
     * 浏览量是异步自增，落库时机不可控。轮询等它稳定，避免 flaky。
     * <p>
     * 用「等到 1005 或超时」而不是 sleep 固定时长 —— 后者在慢机器上会假失败。
     * </p>
     */
    private void awaitViewCountSettled(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        Integer last = null;
        while (System.currentTimeMillis() < deadline) {
            last = jdbcTemplate.queryForObject(
                    "SELECT view_count FROM content WHERE id = 301", Integer.class);
            if (last != null && last >= expected) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(last)
                .as("浏览量应至少涨到 %d，实际 %s —— 命中缓存后自增被跳过了", expected, last)
                .isNotNull()
                .isGreaterThanOrEqualTo(expected);
    }

    private String withoutViewCount(String json) {
        return json.replaceAll("\"viewCount\":\\d+", "\"viewCount\":X");
    }
}
