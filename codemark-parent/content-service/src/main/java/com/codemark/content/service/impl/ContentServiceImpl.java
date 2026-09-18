package com.codemark.content.service.impl;

import com.codemark.content.entity.Content;
import com.codemark.content.mapper.ContentMapper;
import com.codemark.content.service.ContentService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 内容主表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class ContentServiceImpl extends ServiceImpl<ContentMapper, Content> implements ContentService {

}
