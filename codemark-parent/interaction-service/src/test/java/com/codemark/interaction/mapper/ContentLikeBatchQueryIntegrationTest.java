package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.support.MybatisPlusTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code selectLikedContentIds} 的真库行为（H2 + 唯一索引同构）。
 *
 * <p>Seam：Mapper。Service 单测里它是 mock，验不到两件只有真库才知道的事 ——
 * {@code IN} 里的 id 真能命中行，以及唯一索引保证同一 (content,user) 不会重复出现
 * （如果索引丢了，这里会出现同一个 content_id 返回两次）。</p>
 */
@SpringBootTest
class ContentLikeBatchQueryIntegrationTest {

    private static final long USER_ID = 7L;
    private static final long OTHER_USER_ID = 8L;

    @Autowired
    private ContentLikeMapper mapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeAll
    static void initMpMetadata() {
        MybatisPlusTestSupport.initTableInfo(ContentLike.class);
    }

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM content_like");
        insert(1L, 300L, USER_ID);
        insert(2L, 301L, USER_ID);
        insert(3L, 302L, OTHER_USER_ID);
    }

    private void insert(long id, long contentId, long userId) {
        jdbcTemplate.update("INSERT INTO content_like (id, content_id, user_id, created_at) "
                + "VALUES (?, ?, ?, '2026-10-08 10:00:00')", id, contentId, userId);
    }

    @Test
    @DisplayName("只返回该用户点赞过的 id，另一个用户的行不能串进来")
    void returnsOnlyOwnLikes() {
        List<Long> liked = mapper.selectLikedContentIds(USER_ID, List.of(300L, 301L, 302L));

        assertThat(liked).containsExactlyInAnyOrder(300L, 301L);
    }

    @Test
    @DisplayName("一个都没点过 → 空列表，不是 null（调用方不必判空指针）")
    void returnsEmptyWhenNoneMatched() {
        List<Long> liked = mapper.selectLikedContentIds(99L, List.of(300L, 301L));

        assertThat(liked).isEmpty();
    }

    @Test
    @DisplayName("唯一索引保证同一个 (content,user) 存不进第二行 —— 所以查询结果不可能重复")
    void duplicateRowIsRejectedByUniqueIndex() {
        // 这条用例不查 selectLikedContentIds，验的是它的<b>前提</b>：
        // 如果 uk_content_user 丢了，同一 (content,user) 能插两行，
        // 那么批量查询就会把同一个 content_id 返回两次 ——
        // 调用方拿它填详情 liked 还好（contains 幂等），但计数类逻辑会双加。
        assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO content_like (id, content_id, user_id, created_at) "
                        + "VALUES (9, 300, ?, '2026-10-08 11:00:00')", USER_ID))
                .isInstanceOf(DuplicateKeyException.class);

        assertThat(mapper.selectLikedContentIds(USER_ID, List.of(300L))).containsExactly(300L);
    }
}