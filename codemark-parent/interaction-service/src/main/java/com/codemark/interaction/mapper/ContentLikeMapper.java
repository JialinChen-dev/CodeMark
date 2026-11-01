package com.codemark.interaction.mapper;

import com.codemark.common.feign.ContentIdCountVO;
import com.codemark.interaction.entity.ContentLike;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ContentLikeMapper extends BaseMapper<ContentLike> {

    /**
     * 批量取「userId 已点赞的 contentId 子集」（供 content-service 填详情 liked）。
     *
     * <p>一条 IN 查询而不是循环 count：调用方要的是集合成员判断，
     * N 条内容 N 次往返就是把 N+1 搬到网络层。</p>
     *
     * <p>只 SELECT {@code content_id}：调用方只关心命中与否，
     * 多带 created_at 就是白传一遍网络带宽。</p>
     *
     * <p>⚠️ 空集合不能进来 —— {@code IN ()} 是语法错误而不是「没命中」，
     * 由 Service 的卫语句拦掉（与 content-service 的 mapTagsByContentIds 同一道防御）。</p>
     */
    @Select("<script>"
            + "SELECT content_id FROM content_like WHERE user_id = #{userId} "
            + "AND content_id IN "
            + "<foreach collection='contentIds' item='cid' open='(' separator=',' close=')'>#{cid}</foreach>"
            + "</script>")
    List<Long> selectLikedContentIds(@Param("userId") Long userId,
                                     @Param("contentIds") List<Long> contentIds);

    /**
     * 批量 COUNT（Day33 对账的真相源）。
     *
     * <p>⚠️ 没有点赞行的 contentId <b>不出现在结果里</b>（GROUP BY 的天然行为），
     * 由 Service 给每个入参补 0 —— 调用方只信「完整列表」，不信「缺失 key」。</p>
     */
    @Select("<script>"
            + "SELECT content_id AS contentId, COUNT(*) AS count FROM content_like "
            + "WHERE content_id IN "
            + "<foreach collection='contentIds' item='cid' open='(' separator=',' close=')'>#{cid}</foreach>"
            + " GROUP BY content_id"
            + "</script>")
    List<ContentIdCountVO> countByContentIds(@Param("contentIds") List<Long> contentIds);
}
