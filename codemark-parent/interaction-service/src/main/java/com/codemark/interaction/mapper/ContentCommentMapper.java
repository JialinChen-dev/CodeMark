package com.codemark.interaction.mapper;

import com.codemark.common.feign.ContentIdCountVO;
import com.codemark.interaction.entity.ContentComment;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 评论表 Mapper（契约 3.3）。
 * 三条自定义查询，分工不能混：{@link #selectRoots} 分页只作用在<b>根评论</b>上、
 * {@link #countRoots} total 只数<b>根评论</b>、
 * {@link #selectRepliesByRootIds} 一次把当前页所有根评论的回复捞完。
 */
@Mapper
public interface ContentCommentMapper extends BaseMapper<ContentComment> {

        /**
         * 查某内容下的<b>根评论</b>（分页对象）。
         *
         * <p>
         * {@code status = 0} 过滤逻辑删除 —— 删除是逻辑删（status=1），
         * 不过滤的话用户会看到一堆"已删除"占位。
         * </p>
         *
         * <p>
         * {@code created_at DESC, id DESC} 的 id 兜底：同一秒插入的多条评论
         * 只按 created_at 排序时顺序不确定，翻页可能出现重复或漏。
         * </p>
         *
         * <p>
         * 为什么不能和回复合成一条 {@code WHERE parent_id = 0 OR parent_id IN (...)}：
         * LIMIT 会截在回复上 —— 「3 根 + 97 回复」时第一页可能一条根评论都取不到
         * （按 created_at 倒序，最新的 10 条全是回复），而 total 根本算不出来。
         * 这是 Day22 分页口径错一半的根源。
         * </p>
         */
        @Select("""
                        SELECT * FROM content_comment
                         WHERE content_id = #{contentId}
                           AND parent_id = 0
                           AND status = 0
                         ORDER BY created_at DESC, id DESC
                         LIMIT #{offset}, #{size}
                        """)
        List<ContentComment> selectRoots(@Param("contentId") Long contentId,
                        @Param("offset") long offset,
                        @Param("size") long size);

        /**
         * 按内容统计<b>根评论</b>数（分页 total）。
         *
         * <p>
         * ⚠️ 绝不能 {@code COUNT(*)} 全表 —— 那是 3 根 + 97 回复 = 100，
         * 前端会显示 10 页，翻到第 2 页却是空白（因为根评论只有 3 条）。
         * </p>
         */
        @Select("""
                        SELECT COUNT(*) FROM content_comment
                         WHERE content_id = #{contentId}
                           AND parent_id = 0
                           AND status = 0
                        """)
        long countRoots(@Param("contentId") Long contentId);

        /**
         * 一次捞出<b>多条</b>根评论下的所有回复。
         *
         * <p>
         * 为什么必须「一次」：每条根评论查一次是 N+1，
         * N = 每页根评论数（默认 10）—— 10 次数据库往返，慢且把连接池占满。
         * </p>
         *
         * <p>
         * 排序按 created_at <b>升序</b>：回复是「按时间往下追加」的，
         * 倒序的话最新回复压在最后，用户要滚到底才看得到。
         * </p>
         */
        @Select("""
                        <script>
                        SELECT * FROM content_comment
                         WHERE parent_id IN
                         <foreach collection="rootIds" item="rid" open="(" separator="," close=")">#{rid}</foreach>
                           AND status = 0
                         ORDER BY created_at ASC, id ASC
                        </script>
                        """)
        List<ContentComment> selectRepliesByRootIds(@Param("rootIds") List<Long> rootIds);

        /**
         * 批量 COUNT <b>根评论</b>（Day33 通道 C 对账的真相源）。
         *
         * <p>口径必须与 {@link #countRoots} 完全一致：只数
         * {@code parent_id = 0 AND status = 0}。回复不计入 ——
         * 否则 {@code content.comment_count} 与列表 total 会永久对不上。</p>
         *
         * <p>没有评论的 contentId 不出现在结果里，由 Service 给每个入参补 0。</p>
         */
        @Select("""
                        <script>
                        SELECT content_id AS contentId, COUNT(*) AS count FROM content_comment
                         WHERE parent_id = 0
                           AND status = 0
                           AND content_id IN
                         <foreach collection="contentIds" item="cid" open="(" separator="," close=")">#{cid}</foreach>
                         GROUP BY content_id
                        </script>
                        """)
        List<ContentIdCountVO> countRootsByContentIds(@Param("contentIds") List<Long> contentIds);

        /**
         * 逻辑删除，且<b>把「当前未删除」写进 WHERE</b>（Day33）。
         *
         * <p>⚠️ 不能用 {@code updateById}：它生成的是 {@code SET status = 1}，不带旧状态条件。
         * 两个并发删除都会读到 status=0、都影响 1 行，于是评论计数被减两次。
         * 影响行数才是「本次是否真的完成 0→1 流转」的判据，调用方据此决定要不要 -1。</p>
         */
        @Update("UPDATE content_comment SET status = 1 WHERE id = #{id} AND status = 0")
        int markDeleted(@Param("id") Long id);
}
