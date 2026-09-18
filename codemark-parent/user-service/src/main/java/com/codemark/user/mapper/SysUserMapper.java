package com.codemark.user.mapper;

import com.codemark.user.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户主表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

}
