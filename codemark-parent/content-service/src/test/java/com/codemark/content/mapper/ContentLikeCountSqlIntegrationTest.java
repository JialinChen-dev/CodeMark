package com.codemark.content.mapper;

import com.codemark.content.entity.Content;
import com.codemark.content.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Day21 计数的 <b>SQL 正确性</b>：H2 真表（MODE=MySQL）+ JdbcTemplate 断言真实行值。
 *
 * <p>Seam：{@link ContentMapper} 的两条 UPDATE。这是全项目里唯一能验证
 * 「{@code AND like_count > 0} 到底有没有写」的地方 ——
 * 把那个条件删掉，Service 层代码一个字都不用改，
 * {@code ContentLikeCountTest} 全绿、MockMvc 测试全绿，只有线上数据会慢慢变负。</p>
 *
 * <p>所以这里不 mock 任何东西，直接看数据库里的数字。</p>
 */
@SpringBootTest
class ContentLikeCountSqlIntegrationTest {

    private static final long CONTENT_ID = 901L;

    @Autowired
    private ContentMapper contentMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(Content.class);
    }

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content WHERE id = ?", CONTENT_ID);
        jdbcTemplate.update("INSERT INTO content (id, user_id, title, type, content_text, status, "
                        + "like_count, view_count, comment_count, created_at) "
                        + "VALUES (?, 1, '标题', 1, '正文', 1, 3, 0, 0, '2026-10-05 10:00:00')",
                CONTENT_ID);
    }

    @Test
    @DisplayName("自增：走 SQL 表达式，不是读改写")
    void incrementUsesExpression() {
        int affected = contentMapper.addLikeCount(CONTENT_ID, 1);

        assertThat(affected).isEqualTo(1);
        assertThat(currentCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("自增：一次 +2 也走同一句 SQL（delta 参数化，不是两个方法）")
    void incrementByDelta() {
        contentMapper.addLikeCount(CONTENT_ID, 2);

        assertThat(currentCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("自减：影响 1 行，计数 3 → 2")
    void decrement() {
        int affected = contentMapper.subLikeCountWherePositive(CONTENT_ID);

        assertThat(affected).isEqualTo(1);
        assertThat(currentCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("防负数：计数减到 0 后再减 → 影响 0 行，计数保持 0（不变 -1）")
    void neverGoesNegative() {
        contentMapper.subLikeCountWherePositive(CONTENT_ID); // 3 -> 2
        contentMapper.subLikeCountWherePositive(CONTENT_ID); // 2 -> 1
        contentMapper.subLikeCountWherePositive(CONTENT_ID); // 1 -> 0

        int affected = contentMapper.subLikeCountWherePositive(CONTENT_ID);

        assertThat(affected).isZero();
        assertThat(currentCount()).isZero();
    }

    @Test
    @DisplayName("自减：内容不存在时影响 0 行（与「计数为 0」同值，靠回读区分）")
    void decrementOnMissingContentAffectsNoRow() {
        int affected = contentMapper.subLikeCountWherePositive(999999L);

        assertThat(affected).isZero();
    }

    @Test
    @DisplayName("自增：内容不存在时影响 0 行")
    void incrementOnMissingContentAffectsNoRow() {
        assertThat(contentMapper.addLikeCount(999999L, 1)).isZero();
    }

    /**
     * 业务要求（决策 4）：待审核 / 已下架的内容不允许被点赞。
     *
     * <p>这一层验的是「门禁是<b>原子</b>的」：条件写在同一条 UPDATE 里，
     * 而不是「先查状态、再单独加计数」—— 后者两步之间有个窗口，
     * 内容刚好在这中间被下架时，计数依然会 +1，而作者照样收到通知。
     * 单测 mock 掉 mapper 是看不见这个的（它只看见「我调了 mapper」）。</p>
     */
    @Test
    @DisplayName("自增：内容存在但已下架（status=2）→ 影响 0 行，计数不变")
    void incrementOnOffShelfContentAffectsNoRow() {
        jdbcTemplate.update("UPDATE content SET status = 2 WHERE id = ?", CONTENT_ID);

        assertThat(contentMapper.addLikeCount(CONTENT_ID, 1)).isZero();
        assertThat(currentCount()).as("不可见内容的点赞数一个都不许涨").isEqualTo(3);
    }

    @Test
    @DisplayName("自增：内容存在但待审核（status=0）→ 影响 0 行")
    void incrementOnPendingContentAffectsNoRow() {
        jdbcTemplate.update("UPDATE content SET status = 0 WHERE id = ?", CONTENT_ID);

        assertThat(contentMapper.addLikeCount(CONTENT_ID, 1)).isZero();
    }

    @Test
    @DisplayName("只读计数：内容不存在返回 null（不是 0，两者语义不同）")
    void readCountReturnsNullWhenMissing() {
        // null = 这条内容不存在；0 = 存在但没人点赞。调用方要靠这个区分抛不抛 2001。
        assertThat(contentMapper.selectLikeCount(999999L)).isNull();
    }

    private int currentCount() {
        return jdbcTemplate.queryForObject(
                "SELECT like_count FROM content WHERE id = ?", Integer.class, CONTENT_ID);
    }
}