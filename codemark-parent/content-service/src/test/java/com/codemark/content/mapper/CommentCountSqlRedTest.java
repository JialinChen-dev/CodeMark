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

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Day33 通道 C（Q13 方案 B）：评论计数的 SQL 正确性（红测试）。
 *
 * <p>Seam：H2 真表 + {@link ContentMapper} 的两条 UPDATE。和点赞计数不同，
 * 评论的加法<b>不带 status 门禁</b>：评论是已经发生的事实，内容下架后计数仍应保留；
 * 带了门禁会让「下架窗口内发的评论」永远补不回来。</p>
 *
 * <p>Oracle：直接看库里的数字。任何 mock mapper 的测试都看不见
 * 「{@code AND comment_count > 0} 到底写没写」——把条件删掉，Service 层全绿，只有线上慢慢变负。</p>
 */
@SpringBootTest
class CommentCountSqlRedTest {

    private static final long CONTENT_ID = 911L;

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
                        + "VALUES (?, 1, '标题', 1, '正文', 1, 0, 0, 0, '2026-10-05 10:00:00')",
                CONTENT_ID);
    }

    @Test
    @DisplayName("C11-1：根评论 +1 走 SQL 表达式，0 → 1")
    void addCommentCountIncrementsInSql() throws Exception {
        int affected = (int) addCommentCount().invoke(contentMapper, CONTENT_ID, 1);

        assertThat(affected).isEqualTo(1);
        assertThat(commentCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("C11-2：+1 不带 status 门禁 —— 已下架内容仍要计数（历史事实不能丢）")
    void addCommentCountIgnoresStatusGate() throws Exception {
        jdbcTemplate.update("UPDATE content SET status = 2 WHERE id = ?", CONTENT_ID);

        int affected = (int) addCommentCount().invoke(contentMapper, CONTENT_ID, 1);

        assertThat(affected)
                .as("照抄点赞的 status=1 门禁会让下架期间的评论永远补不回来")
                .isEqualTo(1);
        assertThat(commentCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("C11-3：自减带 >0 下界，0 再减影响 0 行且不变负")
    void subCommentCountNeverGoesNegative() throws Exception {
        int affected = (int) subCommentCount().invoke(contentMapper, CONTENT_ID);

        assertThat(affected).isZero();
        assertThat(commentCount()).isZero();
    }

    @Test
    @DisplayName("C11-3b：自减正常路径 2 → 1")
    void subCommentCountDecrements() throws Exception {
        jdbcTemplate.update("UPDATE content SET comment_count = 2 WHERE id = ?", CONTENT_ID);

        int affected = (int) subCommentCount().invoke(contentMapper, CONTENT_ID);

        assertThat(affected).isEqualTo(1);
        assertThat(commentCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("C11-3c：内容不存在时两条 SQL 都影响 0 行（调用方据此跳过，不抛错）")
    void missingContentAffectsNoRow() throws Exception {
        assertThat((int) addCommentCount().invoke(contentMapper, 999999L, 1)).isZero();
        assertThat((int) subCommentCount().invoke(contentMapper, 999999L)).isZero();
    }

    // ------------------------------------------------------------------

    private static Method addCommentCount() {
        try {
            return ContentMapper.class.getMethod("addCommentCount", Long.class, int.class);
        } catch (NoSuchMethodException e) {
            fail("尚未实现：ContentMapper.addCommentCount(Long id, int delta)");
            return null;
        }
    }

    private static Method subCommentCount() {
        try {
            return ContentMapper.class.getMethod("subCommentCountWherePositive", Long.class);
        } catch (NoSuchMethodException e) {
            fail("尚未实现：ContentMapper.subCommentCountWherePositive(Long id)");
            return null;
        }
    }

    private int commentCount() {
        Integer value = jdbcTemplate.queryForObject(
                "SELECT comment_count FROM content WHERE id = ?", Integer.class, CONTENT_ID);
        return value == null ? 0 : value;
    }
}
