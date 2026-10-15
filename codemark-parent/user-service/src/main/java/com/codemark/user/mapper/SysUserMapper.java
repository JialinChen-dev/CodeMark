package com.codemark.user.mapper;

import com.codemark.user.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用户主表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 后台用户列表分页（契约 4.3）。
     *
     * <p>⚠️ 投影<b>列全</b>（含 password）而 VO 会裁掉——这里的取舍是：
     * 后台列表需要 username/createdAt，少一两列就得写两次 SQL，
     * 而真正的防线在 {@code AdminUserVO} 上<b>没有 password 字段</b>，
     * 那里才是防线；投影裁列只当第二层。
     * 换句话说：防线不能建在"记得别查出来"上。</p>
     *
     * <p>{@code status} 传的是<b>库里语义</b>（1 正常 / 0 禁用），
     * 由 {@code AdminUserPageParams} 翻译好再进来。null = 不筛选。</p>
     *
     * <p>排序 {@code created_at DESC, id DESC}：id 兜底是为了同秒注册的用户之间
     * 顺序稳定，否则翻页可能出现重复或漏掉一条。</p>
     */
    @Select("<script>"
            + "SELECT * FROM sys_user "
            + "<where>"
            +   "<if test='keyword != null and keyword != \"\"'>"
            +     "AND (username LIKE CONCAT('%', #{keyword}, '%') "
            +          "OR nickname LIKE CONCAT('%', #{keyword}, '%'))"
            +   "</if>"
            +   "<if test='status != null'>AND status = #{status}</if>"
            + "</where>"
            + "ORDER BY created_at DESC, id DESC "
            + "LIMIT #{offset}, #{size}"
            + "</script>")
    List<SysUser> selectAdminPage(@Param("offset") long offset,
                                   @Param("size") long size,
                                   @Param("keyword") String keyword,
                                   @Param("status") Byte status);

    /**
     * 后台用户列表的总数，筛选条件必须与 {@link #selectAdminPage} 完全一致。
     *
     * <p>⚠️ 两处条件写两遍是本项目<b>刻意接受</b>的重复：
     * 抽成一个共享片段要用 {@code <sql id="..."> + <include>}，但注解式 SQL
     * 不支持 include；而这里错一处的后果是「total 和实际条数对不上」，
     * 前端据此算出的总页数是错的 —— 翻到最后一页会是空白。
     * 写两遍 + 各配一条测试，比引入一套新机制便宜。</p>
     */
    @Select("<script>"
            + "SELECT COUNT(*) FROM sys_user "
            + "<where>"
            +   "<if test='keyword != null and keyword != \"\"'>"
            +     "AND (username LIKE CONCAT('%', #{keyword}, '%') "
            +          "OR nickname LIKE CONCAT('%', #{keyword}, '%'))"
            +   "</if>"
            +   "<if test='status != null'>AND status = #{status}</if>"
            + "</where>"
            + "</script>")
    Long countAdmin(@Param("keyword") String keyword, @Param("status") Byte status);
}