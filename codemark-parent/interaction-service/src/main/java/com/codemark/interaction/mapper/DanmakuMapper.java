package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.Danmaku;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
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

    /**
     * Day35-D 增量拉取：游标（keyset）分页，只取「游标之后」的行。
     *
     * <p>与 {@link #selectByContentIdAndRange} 的差别不是「分页」而是<b>访问模式</b>：
     * 区间查询每次都要从 {@code play_time = start} 开始走索引并回表，
     * 而这里从 {@code since} 直接定位到索引中的起点，跳过前面所有行 ——
     * 代价是随机访问消失：只能向前、拿不到总数、也不能跳页。</p>
     *
     * <p>为什么游标是 {@code (play_time, id)} 而不是单个 {@code play_time}：
     * {@code play_time} 是 {@code decimal(10,2)}，同一秒内几十条弹幕共享同一个值，
     * 只用 {@code play_time > ?} 会把这一批「等于游标」的行永久跳过（丢数据）。
     * 复合游标用 id 打破平局，才能保证不重不漏。</p>
     *
     * <p>⚠️ 仍有一个前提：新写入行的 {@code play_time} 必须单调不减。用户在当前播放点
     * 发的弹幕满足这条；但「回到 10 秒补发一条」这类回填会被游标漏掉 ——
     * 所以增量通道只用于直播/播放中的补洞，历史回看仍走区间查询。</p>
     */
    @Select("SELECT id, content_id, user_id, text, play_time, color, mode, created_at "
            + "FROM danmaku WHERE content_id = #{contentId} "
            + "AND (play_time > #{since} OR (play_time = #{since} AND id > #{sinceId})) "
            + "ORDER BY play_time, id LIMIT #{limit}")
    List<Danmaku> selectSince(@Param("contentId") Long contentId,
                              @Param("since") BigDecimal since,
                              @Param("sinceId") Long sinceId,
                              @Param("limit") int limit);

    /**
     * Day32 幂等批量落库：一条 SQL 插 N 行，主键已存在时不报错也不改写。
     *
     * <p>为什么不用 {@code saveBatch}：MP 的批量插入靠 {@code INSERT} 循环 + JDBC batch，
     * 遇到重复主键会抛 {@code DuplicateKeyException} 让整批回滚 ——
     * 而 Kafka 至少一次投递下「重复」是常态，不是异常。消费端要的是「重复即跳过」。</p>
     *
     * <p>为什么冲突分支写 {@code id = id} 而不是 {@code text = VALUES(text)}：
     * 后者是真实行更新（影响行数 2、binlog 有记录），语义变成「新消息覆盖旧数据」，
     * 于是幂等跳过被伪装成一次正常更新，排查时看不出重复投递。
     * {@code id = id} 是 no-op：MySQL 对 no-op 行返回影响行数 0。</p>
     *
     * <p>⚠️ {@code created_at}/{@code updated_at} 显式传 {@code sentAt}，不依赖
     * MP 的 {@code strictInsertFill} —— 手写 SQL 不经过那段填充逻辑，漏传就是 NOT NULL 报错
     * 或者库里时间变成「落库时间」而不是「发送时间」。</p>
     *
     * @return 影响行数（MySQL：新增 1 / no-op 0）；整批全重复时为 0，消费端据此打 warn
     */
    @Insert("<script>"
            + "INSERT INTO danmaku (id, content_id, user_id, text, play_time, color, mode, created_at, updated_at) "
            + "VALUES <foreach collection='list' item='e' separator=','>"
            + "(#{e.id}, #{e.contentId}, #{e.userId}, #{e.text}, #{e.playTime}, #{e.color}, #{e.mode}, "
            + "#{e.createdAt}, #{e.createdAt})"
            + "</foreach> "
            + "ON DUPLICATE KEY UPDATE id = id"
            + "</script>")
    int insertIgnoreDuplicate(@Param("list") List<Danmaku> rows);
}