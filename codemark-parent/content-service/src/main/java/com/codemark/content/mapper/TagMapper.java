package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.Tag;
import com.codemark.content.vo.TagVO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * 标签表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface TagMapper extends BaseMapper<Tag> {

    /**
     * 标签列表，附带每个标签下**已发布**内容数（见 TagMapper.xml 里关于 status 过滤的说明）。
     */
    List<TagVO> selectTagList();
}
