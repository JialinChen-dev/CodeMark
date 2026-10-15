package com.codemark.user.mapper;

import com.codemark.user.entity.SysUserRole;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用户角色表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface SysUserRoleMapper extends BaseMapper<SysUserRole> {

    /**
     * 查询用户所有角色编码
     *
     * @param userId 用户 ID
     * @return 角色编码列表，如 ["user", "admin"]
     */
    @Select("SELECT role_code FROM sys_user_role WHERE user_id = #{userId}")
    List<String> selectRoleCodesByUserId(Long userId);

    /**
     * 批量查多个用户的角色（后台列表用）。
     *
     * <p>不写「先按 id 列表查 sys_user 再逐个查角色」：那是把调用方的 N+1
     * 搬到内部，10 个用户就是 20 条 SQL，页面上看不出差别但数据库能看出。</p>
     *
     * <p>⚠️ {@code <script>} 不是可选的：注解里的 {@code <foreach>} 不包
     * {@code <script>} 就不会被当 XML 解析，报错是
     * {@code Parameter 'userId' not found. Available parameters are [userIds, param1]}。</p>
     */
    @Select("<script>"
            + "SELECT user_id AS userId, role_code AS roleCode FROM sys_user_role "
            + "WHERE user_id IN "
            + "<foreach collection='userIds' item='uid' open='(' separator=',' close=')'>#{uid}</foreach>"
            + "</script>")
    List<SysUserRole> selectRolesByUserIds(@Param("userIds") java.util.List<Long> userIds);
}
