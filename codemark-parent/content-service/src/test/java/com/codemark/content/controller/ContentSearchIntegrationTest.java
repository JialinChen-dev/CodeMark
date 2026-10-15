package com.codemark.content.controller;

import com.codemark.common.feign.UserBriefVO;
import com.codemark.common.result.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 搜索接口的契约集成测试（api.md 2.10）。
 *
 * <p>Seam：HTTP 接口。H2 真库 + MockMvc + MockBean 的 UserFeignClient。
 * 不用 {@code ContentQueryIntegrationTest} 的数据 —— 那个类的 total 被并发用例
 * 的异步自增污染过，共享种子会让这里 flaky。</p>
 *
 * <p><b>这个类存在的第一理由</b>：契约 2.10 的 4 条实现提示里有 3 条
 * 「写成别的样子也不会有任何测试变红」，只有这个层面能钉住：
 * <ol>
 *   <li>keyword 为空返 400（返空结果也对，但前端含义完全不同）</li>
 *   <li>大小写不敏感 + 长度按 trim 后算</li>
 *   <li>只返 status=1（搜出待审核 = 审核这道门形同虚设）</li>
 *   <li>标题命中优先于正文命中</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class ContentSearchIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockBean
    private com.codemark.common.feign.UserFeignClient userFeignClient;

    @BeforeEach
    void cleanAndSeed() {
        jdbcTemplate.update("DELETE FROM content_tag_rel");
        jdbcTemplate.update("DELETE FROM video_meta");
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("DELETE FROM tag");

        // 301 标题命中「Redis」；302 只正文命中「Redis」（验证正文也参与匹配）
        seed(301, 7, "Redis 缓存穿透怎么解决", "正文讲缓存");
        seed(302, 8, "MySQL 索引那点事", "正文里提了一句 Redis");
        // 303 大小写混合，验证大小写不敏感
        seed(303, 7, "redis 的另外 8 个问题", "正文无关");
        // 304 待审核：标题含 Redis，但**绝不能**被搜出来
        seed(304, 7, "待审核的 Redis 内容", "正文");
        jdbcTemplate.update("UPDATE content SET status = 0 WHERE id = 304");
        // 305 已下架：同上
        seed(305, 7, "已下架的 Redis 内容", "正文");
        jdbcTemplate.update("UPDATE content SET status = 2 WHERE id = 305");

        UserBriefVO u7 = new UserBriefVO();
        u7.setId(7L);
        u7.setNickname("阿七");
        UserBriefVO u8 = new UserBriefVO();
        u8.setId(8L);
        u8.setNickname("小八");
        when(userFeignClient.getBriefs(anyList()))
                .thenReturn(Result.success(List.of(u7, u8)));
    }

    private void seed(long id, long userId, String title, String text) {
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, ?, ?, 1, ?, 1, 0, 0, 0, '2026-09-20 10:00:00')",
                id, userId, title, text);
    }

    // ==================================================================
    // 提示①：keyword 为空必须 400，不能返回空结果
    // ==================================================================

    @Test
    @DisplayName("🔴 keyword 缺失 → 400（不是 200+空列表：两者对前端含义完全不同）")
    void rejectsMissingKeyword() throws Exception {
        mockMvc.perform(get("/api/content/contents/search"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("🔴 keyword 全是空白 → 400（trim 后为空就该拒，不能当「搜全部」）")
    void rejectsBlankKeyword() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    // ==================================================================
    // 提示②：大小写不敏感 + trim 后算长度
    // ==================================================================

    @Test
    @DisplayName("匹配大小写不敏感：keyword=redis 命中 3 条（标题 Redis / 正文 Redis / 标题 redis）")
    void matchesCaseInsensitively() throws Exception {
        // 已发布且含 redis 的是 301(标题 Redis)、302(正文 Redis)、303(标题 redis)
        // 304/305 同样含但状态非 1，不该被算进来 —— 那是 returnsOnlyPublished 单独钉的
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "redis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records[0].id").value("303"))
                .andExpect(jsonPath("$.data.records[1].id").value("301"))
                .andExpect(jsonPath("$.data.records[2].id").value("302"));
    }

    @Test
    @DisplayName("keyword 前后空白被 trim：'  redis  ' 与 'redis' 结果相同")
    void trimsKeywordBeforeMatching() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "  redis  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3));
    }

    // ==================================================================
    // 提示③：只返 status=1
    // ==================================================================

    @Test
    @DisplayName("🔴 只返 status=1：待审核(0)与已下架(2)即使标题命中也不出现")
    void returnsOnlyPublished() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "Redis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records[*].id",
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("304"))))
                .andExpect(jsonPath("$.data.records[*].id",
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("305"))));
    }

    // ==================================================================
    // 提示④：标题命中优先于正文命中
    // ==================================================================

    @Test
    @DisplayName("🔴 标题命中排在正文命中的前面（相关性排序）")
    void titleMatchesComeFirst() throws Exception {
        // 301 标题含 Redis，302 只有正文含 —— 两者相邻时 301 必须在前
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "Redis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].id").value("303"))
                .andExpect(jsonPath("$.data.records[1].id").value("301"))
                .andExpect(jsonPath("$.data.records[2].id").value("302"));
    }

    @Test
    @DisplayName("正文也参与匹配：标题没有但正文有的（302）能被搜出")
    void matchesBodyToo() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "索引"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value("302"));
    }

    // ==================================================================
    // 契约形状：复用 ContentBrief，且带 author / tags
    // ==================================================================

    @Test
    @DisplayName("搜索结果的 ContentBrief 字段齐全：id 是字符串、author 内联、无正文大字段")
    void returnsContentBriefShape() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "Redis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.pages").value(1))
                .andExpect(jsonPath("$.data.records[0].id").isString())
                .andExpect(jsonPath("$.data.records[0].author.nickname").value("阿七"))
                .andExpect(jsonPath("$.data.records[0].tags").isArray())
                .andExpect(jsonPath("$.data.records[0].contentText").doesNotExist());
    }

    @Test
    @DisplayName("分页：page/size 生效，total 是命中总数而非当页数")
    void paginatesSearch() throws Exception {
        mockMvc.perform(get("/api/content/contents/search")
                        .param("keyword", "Redis").param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.pages").value(3))
                .andExpect(jsonPath("$.data.records.length()").value(1))
                // 相关性排序下的第 2 条：标题命中的 301 排在只有正文命中的 302 之前
                .andExpect(jsonPath("$.data.records[0].id").value("301"));
    }

    @Test
    @DisplayName("非法 page/size 不 400（与列表接口同一套归一化：非法值当未传）")
    void toleratesInvalidPagination() throws Exception {
        mockMvc.perform(get("/api/content/contents/search")
                        .param("keyword", "Redis").param("page", "abc").param("size", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(10));
    }

    @Test
    @DisplayName("keyword 超 32 字符 → 400（契约约束，不是静默截断）")
    void rejectsTooLongKeyword() throws Exception {
        mockMvc.perform(get("/api/content/contents/search")
                        .param("keyword", "a".repeat(33)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("🔴 路由不被 /contents/{contentId} 抢走（声明顺序在前，靠 Spring 精确匹配兜底）")
    void searchIsNotSwallowedByDetailRoute() throws Exception {
        // `/api/content/contents/{contentId}` 声明在 search **之前**。
        // 若哪天框架改成按声明顺序匹配（或者加了路径变量约束），
        // "search" 会被当 contentId 绑成 Long → 400/404，搜索整体失效。
        // 这条测试就是钉住「声明顺序不决定命中」。
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "Redis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].id").exists());
    }

    @Test
    @DisplayName("搜不到 → 200 + 空 records + 真实 total=0（不是 404）")
    void noMatchReturnsEmptyPage() throws Exception {
        mockMvc.perform(get("/api/content/contents/search").param("keyword", "不存在的关键词xyz"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records.length()").value(0));
    }
}