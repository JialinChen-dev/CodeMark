package com.codemark.content.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.codemark.content.entity.ChunkPart;
import org.apache.ibatis.annotations.Mapper;

/**
 * 分片记账表。只用到 {@code BaseMapper} 的 insert —— 查询侧一律走磁盘目录，
 * 见 {@link ChunkPart} 的 Javadoc：磁盘才是进度的真相来源。
 */
@Mapper
public interface ChunkPartMapper extends BaseMapper<ChunkPart> {
}
