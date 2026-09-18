package com.codemark.content.service.impl;

import com.codemark.content.entity.ContentTagRel;
import com.codemark.content.mapper.ContentTagRelMapper;
import com.codemark.content.service.ContentTagRelService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 内容-标签关联表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class ContentTagRelServiceImpl extends ServiceImpl<ContentTagRelMapper, ContentTagRel> implements ContentTagRelService {

}
