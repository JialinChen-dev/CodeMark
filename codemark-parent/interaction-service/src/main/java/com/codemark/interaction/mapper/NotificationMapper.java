package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.Notification;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 系统通知表 Mapper（契约 3.9–3.11）。
 *
 * <p>三条<b>刻意带条件</b>的写/读语句，全是安全边界：</p>
 * <ul>
 *   <li>{@link #updateReadByIdAndReceiver} —— WHERE 带 receiver_id。
 *       去掉它就是 IDOR：用户遍历 id 能把全站通知都标已读。</li>
 *   <li>{@link #countUnread} / {@link #countNotifications} ——
 *       receiver_id 恒定，少了它就会算成全站未读数。</li>
 * </ul>
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {

    /**
     * 标记单条已读，<b>WHERE 强制带 receiver_id</b>。
     *
     * <p>返回值 0 有两种含义，都不该报错：已读过了 / 根本不是这条用户的通知。
     * 区分它们对用户没有意义，而且区分了反而泄漏「这条通知存在但不属于你」。</p>
     *
     * <p>SQL 刻意<b>不带 {@code AND is_read = 0}</b>：加上虽然能少一次无用更新，
     * 但会让「已读的再标一次」返回影响 0 行 —— 与「不存在的通知」混成同一个信号，
     * 反而更难排查。这里让 UPDATE 无脑执行，正确性由返回值语义承担。</p>
     */
    @Update("UPDATE notification SET is_read = 1, updated_at = NOW() "
            + "WHERE id = #{id} AND receiver_id = #{receiverId}")
    int updateReadByIdAndReceiver(@Param("id") Long id, @Param("receiverId") Long receiverId);

    /** 全部已读，同样强制带 receiver_id。 */
    @Update("UPDATE notification SET is_read = 1, updated_at = NOW() "
            + "WHERE receiver_id = #{receiverId} AND is_read = 0")
    int markAllRead(@Param("receiverId") Long receiverId);

    /** 未读数（契约 3.10，顶栏红点）。 */
    @Select("SELECT COUNT(*) FROM notification WHERE receiver_id = #{receiverId} AND is_read = 0")
    long countUnread(@Param("receiverId") Long receiverId);

    /**
     * 列表（契约 3.9）。{@code isRead}/{@code type} 为 null 时不参与筛选。
     *
     * <p>契约 3.11 第 7 条：不提供排序参数，{@code created_at DESC} 写死在 SQL 里 ——
     * 通知的时间顺序就是它的意义，没有"最热通知"这种产品语义。</p>
     */
    @Select("""
            <script>
            SELECT * FROM notification
             WHERE receiver_id = #{receiverId}
             <if test="isRead != null"> AND is_read = #{isRead} </if>
             <if test="type != null"> AND type = #{type} </if>
             ORDER BY created_at DESC, id DESC
             LIMIT #{offset}, #{size}
            </script>
            """)
    List<Notification> selectNotifications(@Param("receiverId") Long receiverId,
                                           @Param("isRead") Integer isRead,
                                           @Param("type") Integer type,
                                           @Param("offset") int offset,
                                           @Param("size") int size);

    /** 列表 total，与 selectNotifications 的筛选条件必须成对维护。 */
    @Select("""
            <script>
            SELECT COUNT(*) FROM notification
             WHERE receiver_id = #{receiverId}
             <if test="isRead != null"> AND is_read = #{isRead} </if>
             <if test="type != null"> AND type = #{type} </if>
            </script>
            """)
    long countNotifications(@Param("receiverId") Long receiverId,
                            @Param("isRead") Integer isRead,
                            @Param("type") Integer type);

    /**
     * 「同一人对同一关联对象说过同样的话」是否已通知过（Day27）。
     *
     * <h3>它<b>不是</b>正确性机制</h3>
     * <p>唯一索引 {@code uk_receiver_type_biz_actor} 只有 4 列，不含 {@code content}。
     * 而评论通知的 {@code related_id} 按契约必须填 contentId（前端拿它跳内容详情），
     * 于是「同一个人对同一条内容连发三条评论」在索引看来是同一件事。
     * 这条查询把 content 补进判重：<b>说了同样的话不重复通知，说了不同的话各有一条</b>。</p>
     *
     * <p>⚠️ 它是<b>前置查询</b>，TOCTOU 与 {@code ContentLikeServiceImpl.insertLikeRow}
     * 的前置查询同一个问题：并发下两个请求可能都查不到、都往下走。
     * 所以它只用来「减少无谓冲突」，<b>真正的唯一性仍然靠唯一索引</b> ——
     * 也就是 {@code NotificationServiceImpl} 里 catch 的那个 DuplicateKeyException。
     *
     * <p>为什么加这条索引：否则「同一人对同一内容发 3 条评论」每次都要
     * 靠插入撞唯一索引才发现重复，代价是构造异常 + 回滚，实测比 SELECT 慢数倍。
     * 这条索引让判重退化成一次索引查找。</p>
     */
    @Select("SELECT COUNT(*) FROM notification "
            + "WHERE receiver_id = #{receiverId} AND type = #{type} "
            + "AND related_id = #{relatedId} AND actor_id = #{actorId} AND content = #{content}")
    long countSameTextNotification(@Param("receiverId") Long receiverId,
                                   @Param("type") Byte type,
                                   @Param("relatedId") Long relatedId,
                                   @Param("actorId") Long actorId,
                                   @Param("content") String content);
}
