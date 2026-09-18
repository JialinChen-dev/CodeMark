package com.codemark.content.service.impl;

import com.codemark.content.entity.Tag;
import com.codemark.content.mapper.TagMapper;
import com.codemark.content.service.TagService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 标签表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class TagServiceImpl extends ServiceImpl<TagMapper, Tag> implements TagService {

}
