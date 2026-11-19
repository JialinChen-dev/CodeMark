package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.codemark.content.entity.Content;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.common.feign.ContentCountRow;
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
     * <p>
     * 首参 IPage 交给分页插件：业务 SQL 永远不写 LIMIT，拦截器自动改写并补 COUNT。
     * 投影不含 content_text（Day13 决策 1），tagId 筛选用 EXISTS 防重复行。
     * </p>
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
     * {@link #selectBriefPage} 的总数查询（SQL 在同包 XML 的 {@code selectBriefPage_COUNT}）。
     *
     * <h3>⚠️ 这条方法不能省（Day35 压测实测）</h3>
     * <p>
     * 不给 {@code countId} 时，分页插件走 {@code autoCountSql} 用 JSQLParser 解析原 SQL；
     * 而 JSQLParser 的 {@code parseStatement} 内部是「单线程 Executor + FutureTask」，
     * 等于全服务只有一条 SQL 解析线程。列表接口因此在 10 并发就封顶 229 QPS，
     * 线程栈全部停在 {@code FutureTask.get}，与数据库无关。
     * </p>
     *
     * <p>
     * 开关不是方法名后缀，而是 {@code Page#setCountId("selectBriefPage_COUNT")}
     * —— 与 {@link #selectSearchPage_COUNT} 同一套做法。WHERE 必须与主查询逐字一致。
     * </p>
     */
    Long selectBriefPage_COUNT(@Param("type") Integer type,
            @Param("tagId") Long tagId);

    /**
     * 个人主页内容列表分页查询（契约 api.md 1.9），SQL 在同包 XML 里。
     *
     * <p>
     * 不复用 {@link #selectBriefPage}：那条硬编码 {@code status = 1}，
     * 而 1.9 看自己的时候要能翻出待审核与已下架 —— 状态是<b>参数</b>不是常量。
     * 「看别人只给已发布」靠调用方传 1 进来，不是这里再判一次。
     * </p>
     *
     * @param page     分页参数（MyBatis-Plus 约定的首参）
     * @param authorId 作者ID，必填（判定层保证非空）
     * @param status   状态筛选，null = 全部（0/1/2 都要）
     */
    IPage<ContentBriefRow> selectBriefPageByAuthor(IPage<ContentBriefRow> page,
            @Param("authorId") Long authorId,
            @Param("status") Integer status);

    /**
     * 个人主页列表的显式 count（Day35）。开关是
     * {@code Page#setCountId("selectBriefPageByAuthor_COUNT")}。
     *
     * <p>
     * 不加就会走 {@code autoCountSql} 的 JSQLParser 单线程解析路径 ——
     * 与 {@link #selectBriefPage_COUNT} 是同一处瓶颈。WHERE 必须与
     * {@link #selectBriefPageByAuthor} 逐字一致，否则 total 与实际页数对不上。
     * </p>
     */
    Long selectBriefPageByAuthor_COUNT(@Param("authorId") Long authorId,
            @Param("status") Integer status);

    /**
     * 后台审核列表分页（契约 4.1），SQL 在同包 XML 里。
     *
     * <h3>⚠️ 为什么不复用 {@link #selectBriefPageByAuthor}</h3>
     * <p>
     * 那条硬编码 {@code c.user_id = #{authorId}} ——
     * 审核队列是<b>跨作者</b>的，没有「当前审核员」这个维度。
     * 而且作者版按 {@code id DESC} 排序（个人主页关心自己的时间线），
     * 审核队列要按<b>提交时间</b>排（先来先审，管理员才不会被新稿淹没）。
     * </p>
     *
     * <h3>⚠️ 状态是参数不是常量</h3>
     * <p>
     * 公开列表硬编码 {@code status = 1}，审核列表要能翻 0/1/2 任意状态 ——
     * 管理员要能回看「昨天下架了哪些」，那正是状态=2。
     * 而「不传 status」时传进来的是 0（待审核）而不是 null，
     * 因为审核队列的默认语义就是「只看待办」，
     * 「看全部」是显式传 all → null。
     * </p>
     *
     * <p>
     * ⚠️ 同样<b>不</b>硬编码 status=1：复用公开列表那条会让审核队列
     * 永远看不到待审内容 —— 那正是它最该显示的东西。
     * </p>
     *
     * @param page    分页参数
     * @param status  状态筛选，<b>null = 不筛选</b>（契约的 all）
     * @param keyword 标题模糊匹配，null = 不筛选
     */
    IPage<ContentBriefRow> selectAdminPage(IPage<ContentBriefRow> page,
            @Param("status") Integer status,
            @Param("keyword") String keyword);

    /**
     * 后台审核列表的显式 count（Day35）。开关是
     * {@code Page#setCountId("selectAdminPage_COUNT")}。
     *
     * <p>
     * 不加会走 {@code autoCountSql} 的 JSQLParser 单线程解析路径 ——
     * 与 {@link #selectBriefPage_COUNT} 是同一处瓶颈。筛选条件必须与
     * {@link #selectAdminPage} 逐字一致，否则 total 与实际页数对不上。
     * </p>
     */
    Long selectAdminPage_COUNT(@Param("status") Integer status,
            @Param("keyword") String keyword);

    /**
     * 公开搜索分页（契约 api.md 2.10），SQL 在同包 XML 里。
     *
     * <h3>⚠️ 为什么不复用 {@link #selectAdminPage}</h3>
     * <p>
     * 那条的 {@code status} 是参数（审核要看 0/1/2），搜索<b>永远</b>只看已发布 ——
     * 让调用方"记得传 1"等于把安全边界交给每个调用点：将来新增一个搜索入口忘了传，
     * 待审核内容就被搜出来了，而这种漏没有任何测试会红。
     * </p>
     * <p>
     * 所以这里把 {@code status = 1} 写死成常量：搜索接口<b>不存在</b>
     * 「搜出未发布内容」这种状态。
     * </p>
     *
     * <h3>⚠️ 为什么不复用 {@link #selectBriefPage}</h3>
     * <p>
     * 那条的排序是 {@code id DESC}（时间线），搜索要按相关性 ——
     * 标题命中排在正文命中的前面，否则用户搜「Redis」会先看到正文里
     * 顺带提了一句 Redis 的老文章。
     * </p>
     *
     * @param page    分页参数
     * @param keyword 已 trim 过的关键词，非空（Service 层校验并 400）
     */
    IPage<ContentBriefRow> selectSearchPage(IPage<ContentBriefRow> page,
            @Param("keyword") String keyword);

    /**
     * {@link #selectSearchPage} 的总数查询（SQL 在同包 XML 的
     * {@code selectSearchPage_COUNT}）。
     *
     * <h3>⚠️ 这条方法不能省</h3>
     * <p>
     * 分页插件求总数时会把原查询的 WHERE <b>连 ORDER BY 一起</b>塞进
     * {@code SELECT COUNT(*)}，而搜索的排序是 {@code (LOWER(c.title) LIKE ...) DESC}
     * —— 聚合里引用未分组的列，数据库直接报语法错（实测 H2 报
     * 「Column "c.title" must be in the GROUP BY list」，MySQL ONLY_FULL_GROUP_BY
     * 同样拒绝）。
     * </p>
     *
     * <p>
     * <b>这不是靠方法名后缀生效的</b>（我一开始以为那样写，试了没用 ——
     * count 语句根本没被调用）。真正开关是 {@code Page#setCountId("selectSearchPage_COUNT")}，
     * 官方文档「其他注意事项/Page 类」里写的是 {@code countId：XML 自定义 count 查询的 statementId}。
     * 本方法只是让那个 statementId 在 Mapper 上有个声明。
     * </p>
     *
     * <p>
     * ⚠️ SQL 里两处的 WHERE 条件必须逐字一致（都是 {@code status = 1} + 同样的 LIKE），
     * 少一个就会让 total 把待审核内容算进去。
     * </p>
     */
    Long selectSearchPage_COUNT(@Param("keyword") String keyword);

    /**
     * 按用户批量聚合「已发布内容数 / 获赞总数」（契约 1.6 的统计数据源）。
     *
     * <p>
     * 一次 GROUP BY 回全部，调用方拿到的行数 = 有已发布内容的用户数；
     * 没内容的用户<b>不出现</b>在结果里，由调用方补 0 —— 而不是这里对每个人单独 COUNT。
     * 后者会把 N+1 从列表场景搬到这里：10 个作者就是 10 条 SQL。
     * </p>
     *
     * @param userIds 用户ID列表；调用方保证非空（空列表会让 IN () 变成语法错误）
     */
    List<ContentStatsVO> selectStatsByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 原子自增点赞数（Day21）。<b>影响行数</b>是判据：1 = 加上了，0 = 内容不存在。
     *
     * <p>
     * SQL 里做加法而不是 Java 读出来加一再写回：后者是读改写，
     * 并发下会丢更新（实测 20 并发各+1，最终只到 1）。
     * </p>
     *
     * <p>
     * ⚠️ 计数类字段禁用 {@code updateById} —— 它本质也是读改写
     * （{@code SET like_count = ?} 带上读到的旧值），并发下同样丢。
     * </p>
     *
     * <p>⚠️ {@code status = 1} 是点赞门禁，写在同一条 UPDATE 里才原子：先查状态再加计数会留窗口。
     *  {@code subLikeCountWherePositive} <b>刻意不带</b>它，否则内容下架后用户撤不掉自己的赞。</p>
     */
    @Update("UPDATE content SET like_count = like_count + #{delta} "
            + "WHERE id = #{id} AND status = 1")
    int addLikeCount(@Param("id") Long id, @Param("delta") int delta);

    /**
     * 原子自减点赞数，且<b>把下界写进 SQL 条件里</b>（Day21 防负数）。
     *
     * <p>
     * 返回 0 有两种含义：内容不存在，或计数已经是 0。
     * 调用方需要区分（前者抛 2001，后者返回 0），所以要再回读一次。
     * </p>
     *
     * <p>
     * 为什么条件写在 SQL 而不是 Java 里 if 一下：check 和 use 之间有间隙，
     * 仍然是 TOCTOU。这个错误不报错、接口全绿，只是数会慢慢变负。
     * </p>
     */
    @Update("UPDATE content SET like_count = like_count - 1 WHERE id = #{id} AND like_count > 0")
    int subLikeCountWherePositive(@Param("id") Long id);

    /**
     * 带乐观锁的状态流转（Day24，契约 4.2）。
     *
     * <h3>⚠️ 这条 SQL 是本项目里唯一能真正拦住并发审核的东西</h3>
     * <p>
     * {@code updateById} 拦不住：它生成的是 {@code SET status = ?}，
     * 不带 {@code WHERE status = from}，两个管理员同时点「通过」会
     * <b>后写的直接覆盖先写的</b>，而两边都返回成功、审计表还多出两行，
     * 看起来像「审了两次」，实际有一次是无效覆盖。
     * </p>
     *
     * <p>
     * 把「我读到的状态」写进 WHERE 之后：第一个人的 UPDATE 影响 1 行，
     * 第二个人的 WHERE 不匹配、影响 <b>0 行</b>，Service 据此抛
     * {@code CONCURRENT_MODIFICATION(4001)} → HTTP 409，
     * 前端提示「已被他人修改，请刷新后重试」。
     * </p>
     *
     * <p>
     * <b>返回影响行数是这条方法存在的全部理由</b>：
     * 不返回就无从判断乐观锁有没有生效，
     * 「0 行」会被当成「更新成功但没变化」而静默放过去。
     * </p>
     *
     * <p>
     * ⚠️ 禁用 {@code updateById} 改 status —— 理由与禁用它改 like_count 一样，
     * 只是这里丢的是「谁在什么时候改的」而不是计数。
     * </p>
     */
    @Update("UPDATE content SET status = #{to} WHERE id = #{id} AND status = #{from}")
    int updateStatus(@Param("id") Long id, @Param("from") Byte from, @Param("to") Byte to);

    /**
     * 批量统计各用户的<b>全部</b>内容数（契约 4.3，后台用户列表用）。
     *
     * <h3>⚠️ 口径是「全部」而不是「已发布」，这是刻意的</h3>
     * <p>
     * 管理员要看到全部，普通用户只能看到已发布（那是
     * {@code /internal/contents/stats} 的口径）。
     * 两者<b>不能互相复用</b>：复用会让后台列表里的数字悄悄变小 ——
     * 一个发了 50 条、47 条被下架的用户，在后台看起来只有 3 条，
     * 管理员据此判断「这人没产出」而实际上他刷了 50 条。
     * 这正是后台要抓的行为。
     * </p>
     *
     * <h3>⚠️ 没有内容的用户<b>不出现</b>在结果里</h3>
     * <p>
     * 不是 {@code contentCount = 0} 的行。GROUP BY 的天然行为就是这样，
     * 而调用方必须 {@code getOrDefault(id, 0)} 补齐 ——
     * 这条约定写在 {@code ContentCountRow} 的类注释里，两边都要看。
     * </p>
     *
     * <p>
     * 用一次 GROUP BY 而不是循环里逐个 COUNT：
     * 后台列表一页 10 个用户，逐个查就是 10 条 SQL。
     * </p>
     */
    @Select("<script>"
            + "SELECT user_id AS userId, COUNT(*) AS contentCount "
            + "FROM content "
            + "WHERE user_id IN "
            + "<foreach item='id' collection='userIds' open='(' separator=',' close=')'>#{id}</foreach>"
            + "GROUP BY user_id"
            + "</script>")
    List<ContentCountRow> countAllByUserIds(@Param("userIds") List<Long> userIds);

    /**
     * 只读点赞数。内容不存在返回 {@code null} 而非 0 ——
     * 「不存在」与「存在但没人点赞」在调用方那里要走出两条不同的路。
     * </p>
     */
    @Select("SELECT like_count FROM content WHERE id = #{id}")
    Integer selectLikeCount(@Param("id") Long id);

    /**
     * 只读浏览量（E16：不进缓存，命中路径仍读 DB 取实时值）。
     * 不存在返回 {@code null}（E15）。
     */
    @Select("SELECT view_count FROM content WHERE id = #{id}")
    Integer selectViewCount(@Param("id") Long id);

     /** Redis 宕机时的浏览量回退：单语句原子自增，不读改写。 */
    @Update("UPDATE content SET view_count = view_count + 1 WHERE id = #{id}")
    int incrementViewCount(@Param("id") Long id);

    /** 定时落库：只增不减，避免多实例/重试把 DB 计数改小。 */
    @Update("UPDATE content SET view_count = #{count} WHERE id = #{id} AND view_count < #{count}")
    int updateViewCountIfGreater(@Param("id") Long id, @Param("count") int count);

    /**
     * 只读作者 id。内容不存在返回 {@code null}。
     *
     * <h3>🔴 为什么必须有这条，而不能拿 {@code /internal/contents/stats} 顶替</h3>
     * <p>
     * {@code stats} 的入参是 <b>userIds</b>，口径是「这些<b>用户</b>各有多少已发布内容」，
     * 它返回的 {@code ContentStatsVO.userId} 是<b>入参回显</b>，不是「这条内容的作者」。
     * 而 {@code ContentCommentController.resolveContentAuthor} 一度把 contentId 传给了它，
     * 于是拿回来的是「contentId 自己」当成作者 —— 而 contentId 是 19 位雪花 id，
     * 与任何真实 userId 都不相等，权限判定恒为 false。
     *
     * <p>
     * <b>症状极具误导性</b>：这个调用被 try-catch 包着且失败返回 null，
     * 而 Service 里「contentAuthor 为 null 必须 false」也是对的 ——
     * 两处都正确地处理了「拿不到作者」，于是<b>没有任何报错</b>，
     * 只是「内容作者也能删自己评论区的评论」这条权限<b>从来没生效过</b>。
     *
     * <p>
     * <b>可复用的判据</b>：<b>语义不同的两个查询不能互相顶替</b> ——
     * 参数类型一样（都是 Long 列表）不代表口径一样。
     * 「查 A 的统计」与「查 B 的作者」返回的 VO 字段长得像，都是 id + 计数，
     * 于是编译器与 IDE 都不会拦你，只能靠读 javadoc。
     *
     * <p>
     * 刻意不查 status：待审/已下架的内容也可能有评论，
     * 内容作者清理自己评论区垃圾的权利不该因为内容被下架就消失。
     */
    @Select("SELECT user_id FROM content WHERE id = #{id}")
    Long selectAuthorId(@Param("id") Long id);

    // ------------------------------------------------------------------
    // Day33：计数刷回与评论计数
    // ------------------------------------------------------------------

    /**
     * 刷回点赞数（Day33 通道 A）。
     *
     * <p>⚠️ 条件必须是 {@code <>}，不能照抄浏览量的 {@code <}：
     * 取消点赞时 Redis 41、DB 42，{@code 42 < 41} 为假 —— 用 {@code <} 会让取消永远刷不回去。</p>
     *
     * <p>显式 {@code updated_at = updated_at}：刷回每 5 分钟一次，
     * 不能让内容的更新时间被反复刷新。</p>
     */
    @Update("UPDATE content SET like_count = #{count}, updated_at = updated_at "
            + "WHERE id = #{id} AND like_count <> #{count}")
    int updateLikeCountIfChanged(@Param("id") Long id, @Param("count") int count);

    /**
     * 评论计数 +1（Day33 通道 C）。
     *
     * <p>⚠️ <b>刻意不带 status 门禁</b>：评论是已经发生的事实，内容下架后计数仍应保留；
     * 带门禁会让「下架窗口内发的评论」永远补不回来。点赞的 +1 是另一套语义，不能照抄。</p>
     */
    @Update("UPDATE content SET comment_count = comment_count + #{delta} WHERE id = #{id}")
    int addCommentCount(@Param("id") Long id, @Param("delta") int delta);

    /**
     * 评论计数 -1，下界写进 SQL 条件（防负数）。
     *
     * <p>返回 0 有两种含义：内容不存在，或计数已经是 0。调用方不区分，少计/多计都靠对账修。</p>
     */
    @Update("UPDATE content SET comment_count = comment_count - 1 "
            + "WHERE id = #{id} AND comment_count > 0")
    int subCommentCountWherePositive(@Param("id") Long id);

    /** 评论计数刷回（对账用）；条件同样是 {@code <>} */
    @Update("UPDATE content SET comment_count = #{count}, updated_at = updated_at "
            + "WHERE id = #{id} AND comment_count <> #{count}")
    int updateCommentCountIfChanged(@Param("id") Long id, @Param("count") int count);

    /** 只读评论数；不存在返回 null */
    @Select("SELECT comment_count FROM content WHERE id = #{id}")
    Integer selectCommentCount(@Param("id") Long id);

    /**
     * 对账抽样：活跃内容优先。
     *
     * <p>冷内容两边都是 0，抽它等于白干；按 like_count 倒序抓头部，
     * 真正会漂移的正是这些内容。</p>
     */
    @Select("SELECT id FROM content WHERE status = 1 ORDER BY like_count DESC LIMIT #{limit}")
    List<Long> selectActiveIds(@Param("limit") int limit);
}
