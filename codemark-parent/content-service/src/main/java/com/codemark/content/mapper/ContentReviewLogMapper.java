package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.ContentReviewLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 审核审计表 Mapper（Day24 L1）。
 *
 * <h3>⚠️ 刻意不提供 update / delete</h3>
 * <p>审计表一旦允许改写，它就不再是审计表。
 * 「出事之后查不到记录」和「记录被人改过」是同一个性质的损失 ——
 * 后者更糟，因为它连「被动过」这件事本身都查不出来。</p>
 *
 * <p>要作废一条审计，只能再插一条把状态改回去的记录（由 Service 走同一条审核路径），
 * 这条路径会把 from/to/operator 一起记下来。</p>
 *
 * @author codemark
 * @since 2026-10-09
 */
@Mapper
public interface ContentReviewLogMapper extends BaseMapper<ContentReviewLog> {

    /**
     * 某条内容的全部审核记录，按时间倒序。
     *
     * <p>倒序而不是正序：排查问题的人最先想看的是<b>最近一次</b>改动。
     * {@code id DESC} 兜底是为了同毫秒的多条记录之间顺序稳定，
     * 否则分页时可能出现重复或漏掉一条。</p>
     *
     * <p>不需要 {@code <script>}：这条 SQL 没有动态部分。
     * {@code <script>} 只在含 {@code <if>}/{@code <foreach>} 时才需要 ——
     * 而缺了它时 MyBatis 报的是 {@code Parameter 'id' not found}，
     * 完全看不出「少了 script 标签」这回事。</p>
     */
    @Select("SELECT * FROM content_review_log "
            + "WHERE content_id = #{contentId} "
            + "ORDER BY created_at DESC, id DESC")
    List<ContentReviewLog> selectByContentId(@Param("contentId") Long contentId);
}
