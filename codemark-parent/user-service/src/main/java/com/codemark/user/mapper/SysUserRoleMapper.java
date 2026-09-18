package com.codemark.user.mapper;

import com.codemark.user.entity.SysUserRole;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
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
}
