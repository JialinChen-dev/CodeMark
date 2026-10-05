package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.Danmaku;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

/**
 * 弹幕表 Mapper 接口。
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface DanmakuMapper extends BaseMapper<Danmaku> {

    /**
     * 按视频与时间区间取历史弹幕（契约 3.6）。
     *
     * <p><b>闭区间</b> {@code [start, end]}：{@code BETWEEN} 含两端。
     * 这与契约 3.6 表格里「start / end：闭区间」一致；
     * 写成半开区间会让前端按 60 秒分段时漏掉每段的首尾两条。</p>
     *
     * <p>走 {@code idx_content_play_time(content_id, play_time)} 联合索引：
     * ADR-018 决策 C 实测，6000 条时拉全量 18.8 ms vs 60 秒窗口 4.1 ms。
     * ⚠️ 而这个 4.4 倍<b>有前提</b> —— 补无索引对照组后只剩 3.2 倍：
     * 索引减少 I/O 次数、分段减少结果集大小，两者正交、会互相抵消一部分。
     * 索引与分段都必须做，只做一个拿不到全部收益。</p>
     *
     * <p>服务端<b>不认识「段」这个概念</b>（契约 3.6.1）：
     * 段大小是前端的调用策略，服务端永远只做一件事 {@code WHERE play_time BETWEEN ? AND ?}。
     * 知道这一点很重要 —— 它意味着加「段」不需要改接口，也不需要分段存储。</p>
     */
    @Select("SELECT id, content_id, user_id, text, play_time, color, mode, created_at "
            + "FROM danmaku WHERE content_id = #{contentId} "
            + "AND play_time BETWEEN #{start} AND #{end} "
            + "ORDER BY play_time")
    List<Danmaku> selectByContentIdAndRange(@Param("contentId") Long contentId,
                                            @Param("start") BigDecimal start,
                                            @Param("end") BigDecimal end);
}