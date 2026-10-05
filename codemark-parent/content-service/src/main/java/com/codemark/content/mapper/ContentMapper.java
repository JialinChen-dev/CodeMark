package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.codemark.content.entity.Content;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.content.vo.ContentBriefRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 内容主表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface ContentMapper extends BaseMapper<Content> {

    /**
     * 列表分页查询（契约 api.md 2.2），SQL 在同包 XML 里。
     *
     * <p>首参 IPage 交给分页插件：业务 SQL 永远不写 LIMIT，拦截器自动改写并补 COUNT。
     * 投影不含 content_text（Day13 决策 1），tagId 筛选用 EXISTS 防重复行。</p>
     *
     * @param page  分页参数（MyBatis-Plus 约定的首参）
     * @param type  内容类型筛选，null = 不筛
     * @param tagId 标签筛选，null = 不筛；标签不存在返回空列表（筛选≠引用）
     * @param sort  "LATEST" | "HOT"（已在参数归一化层收敛，XML 里只需二选一）
     */
    IPage<ContentBriefRow> selectBriefPage(IPage<ContentBriefRow> page,
                                           @Param("type") Integer type,
                                           @Param("tagId") Long tagId,
                                           @Param("sort") String sort);

    /**
     * 个人主页内容列表分页查询（契约 api.md 1.9），SQL 在同包 XML 里。
     *
     * <p>不复用 {@link #selectBriefPage}：那条硬编码 {@code status = 1}，
     * 而 1.9 看自己的时候要能翻出待审核与已下架 —— 状态是<b>参数</b>不是常量。
     * 「看别人只给已发布」靠调用方传 1 进来，不是这里再判一次。</p>
     *
     * @param page     分页参数（MyBatis-Plus 约定的首参）
     * @param authorId 作者ID，必填（判定层保证非空）
     * @param status   状态筛选，null = 全部（0/1/2 都要）
     */
    IPage<ContentBriefRow> selectBriefPageByAuthor(IPage<ContentBriefRow> page,
                                                   @Param("authorId") Long authorId,
                                                   @Param("status") Integer status);

    /**
     * 按用户批量聚合「已发布内容数 / 获赞总数」（契约 1.6 的统计数据源）。
     *
     * <p>一次 GROUP BY 回全部，调用方拿到的行数 = 有已发布内容的用户数；
     * 没内容的用户<b>不出现</b>在结果里，由调用方补 0 —— 而不是这里对每个人单独 COUNT。
     * 后者会把 N+1 从列表场景搬到这里：10 个作者就是 10 条 SQL。</p>
     *
     * @param userIds 用户ID列表；调用方保证非空（空列表会让 IN () 变成语法错误）
     */
    List<ContentStatsVO> selectStatsByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 原子自增点赞数（Day21）。<b>影响行数</b>是判据：1 = 加上了，0 = 内容不存在。
     *
     * <p>SQL 里做加法而不是 Java 读出来加一再写回：后者是读改写，
     * 并发下会丢更新（实测 20 并发各+1，最终只到 1）。</p>
     *
     * <p>⚠️ 计数类字段禁用 {@code updateById} —— 它本质也是读改写
     * （{@code SET like_count = ?} 带上读到的旧值），并发下同样丢。</p>
     */
    @Update("UPDATE content SET like_count = like_count + #{delta} WHERE id = #{id}")
    int addLikeCount(@Param("id") Long id, @Param("delta") int delta);

    /**
     * 原子自减点赞数，且<b>把下界写进 SQL 条件里</b>（Day21 防负数）。
     *
     * <p>返回 0 有两种含义：内容不存在，或计数已经是 0。
     * 调用方需要区分（前者抛 2001，后者返回 0），所以要再回读一次。</p>
     *
     * <p>为什么条件写在 SQL 而不是 Java 里 if 一下：check 和 use 之间有间隙，
     * 仍然是 TOCTOU。这个错误不报错、接口全绿，只是数会慢慢变负。</p>
     */
    @Update("UPDATE content SET like_count = like_count - 1 WHERE id = #{id} AND like_count > 0")
    int subLikeCountWherePositive(@Param("id") Long id);

    /**
     * 只读点赞数。内容不存在返回 {@code null} 而非 0 ——
     * 「不存在」与「存在但没人点赞」在调用方那里要走出两条不同的路。</p>
     */
    @Select("SELECT like_count FROM content WHERE id = #{id}")
    Integer selectLikeCount(@Param("id") Long id);
}
