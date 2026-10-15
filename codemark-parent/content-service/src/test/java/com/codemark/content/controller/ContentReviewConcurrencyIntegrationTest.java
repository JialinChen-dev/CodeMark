package com.codemark.content.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 乐观锁的<b>真库</b>验证（Day24）。
 *
 * <p>单测 {@code ContentReviewServiceImplTest} 用 mock 验不了这一条：
 * 它把 {@code updateStatus}  stub 成返回 0，而真正要问的是
 * <b>「H2 的 UPDATE 加上 {@code WHERE status = #{from}} 之后，
 * 影响行数到底会不会真的变成 0」</b>。mock 答不了这个问题，
 * 只能让数据库自己答。</p>
 *
 * <p>这也是「{@code @MockBean} 掩盖所有装配期问题」的另一个例子：
 * 之前所有 content-service 测试都不碰这条 SQL。</p>
 */
@SpringBootTest
class ContentReviewConcurrencyIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private com.codemark.content.mapper.ContentMapper contentMapper;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content");
        jdbcTemplate.update("""
                INSERT INTO content (id, user_id, title, type, content_text, status,
                                      view_count, like_count, comment_count, created_at, updated_at)
                VALUES (500, 7, '并发测试稿', 1, '正文', 0, 0, 0, 0, NOW(), NOW())
                """);
    }

    @Test
    @DisplayName("第一个管理员 0 → 1 成功，影响 1 行")
    void firstReviewSucceeds() {
        int affected = contentMapper.updateStatus(500L, (byte) 0, (byte) 1);
        assertThat(affected).isEqualTo(1);
    }

    @Test
    @DisplayName("⚠️ 第二个管理员拿着过时的 from=0 再来 → 影响 0 行（这就是 409 的来源）")
    void secondReviewWithStaleFromAffectsZeroRows() {
        assertThat(contentMapper.updateStatus(500L, (byte) 0, (byte) 1)).isEqualTo(1);

        // 第二个管理员的请求里 from 还是它自己读到的 0（读发生在第一个提交之前）
        int stale = contentMapper.updateStatus(500L, (byte) 0, (byte) 2);

        assertThat(stale).isZero();
        assertThat(statusOf()).isEqualTo(1);   // 状态没被第二个请求覆盖
    }

    @Test
    @DisplayName("from 写错也影响 0 行 —— 乐观锁不是「大概拦一下」，是精确等值")
    void wrongFromAffectsZeroRows() {
        contentMapper.updateStatus(500L, (byte) 0, (byte) 2);
        assertThat(contentMapper.updateStatus(500L, (byte) 0, (byte) 1)).isZero();
    }

    @Test
    @DisplayName("⚠️ updateById 不会拦 —— 同一个状态用 updateById 改得动，证明这层锁是必需的")
    void updateByIdWouldNotBlock() {
        contentMapper.updateStatus(500L, (byte) 0, (byte) 2);

        // 反面对照：MP 的 updateById 只按 id 匹配，是无条件覆盖
        com.codemark.content.entity.Content patch = new com.codemark.content.entity.Content();
        patch.setId(500L);
        patch.setStatus((byte) 1);
        int overwritten = contentMapper.updateById(patch);

        assertThat(overwritten).isEqualTo(1);
        assertThat(statusOf()).isEqualTo(1);   // 已被覆盖，乐观锁拦不住这种写法
    }

    @Test
    @DisplayName("contentCount 口径：数的是全部内容（含待审/已下架），不是只有已发布")
    void contentCountCountsAllStatuses() {
        jdbcTemplate.update("UPDATE content SET status = 2");
        jdbcTemplate.update("""
                INSERT INTO content (id, user_id, title, type, content_text, status,
                                      view_count, like_count, comment_count, created_at, updated_at)
                VALUES (501, 7, '待审第二篇', 1, '正文', 0, 0, 0, 0, NOW(), NOW())
                """);

        var rows = contentMapper.countAllByUserIds(java.util.List.of(7L));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getContentCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("没有内容的用户不在 GROUP BY 结果里 —— 调用方必须补 0，不能当成 0 行数据")
    void userWithoutContentIsAbsentNotZero() {
        var rows = contentMapper.countAllByUserIds(java.util.List.of(7L, 888L));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getUserId()).isEqualTo(7L);
        // 888 查不到行：调用方要 getOrDefault(id, 0)，漏了就会 NPE
    }

    private Integer statusOf() {
        return jdbcTemplate.queryForObject("SELECT status FROM content WHERE id = 500", Integer.class);
    }
}