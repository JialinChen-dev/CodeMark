package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.vo.ContentTagRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 内容-标签关联表 Mapper 接口
 *
 * @author codemark
 * @since 2026-09-10
 */
@Mapper
public interface ContentTagRelMapper extends BaseMapper<ContentTagRel> {

    /**
     * 一次性取回多条内容各自的标签。
     *
     * <p>这个方法存在的唯一理由是避免 N+1：列表接口有 N 条内容要带标签时，
     * 绝不能逐条查，而是一次 IN 全取回，再在内存里按 contentId 分组。</p>
     */
    List<ContentTagRow> selectTagRows(@Param("contentIds") List<Long> contentIds);
}
