package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.codemark.content.entity.Content;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.common.feign.ContentStatsVO;
import com.codemark.content.vo.ContentBriefRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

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
     * 按用户批量聚合「已发布内容数 / 获赞总数」（契约 1.6 的统计数据源）。
     *
     * <p>一次 GROUP BY 回全部，调用方拿到的行数 = 有已发布内容的用户数；
     * 没内容的用户<b>不出现</b>在结果里，由调用方补 0 —— 而不是这里对每个人单独 COUNT。
     * 后者会把 N+1 从列表场景搬到这里：10 个作者就是 10 条 SQL。</p>
     *
     * @param userIds 用户ID列表；调用方保证非空（空列表会让 IN () 变成语法错误）
     */
    List<ContentStatsVO> selectStatsByUserIds(@Param("userIds") List<Long> userIds);
}
