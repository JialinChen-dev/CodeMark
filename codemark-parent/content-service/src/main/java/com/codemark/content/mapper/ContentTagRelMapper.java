package com.codemark.content.mapper;

import com.codemark.content.entity.ContentTagRel;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 内容-标签关联表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface ContentTagRelMapper extends BaseMapper<ContentTagRel> {

}
