package com.codemark.interaction.mapper;

import com.codemark.interaction.entity.ContentLike;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 点赞表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface ContentLikeMapper extends BaseMapper<ContentLike> {

}
