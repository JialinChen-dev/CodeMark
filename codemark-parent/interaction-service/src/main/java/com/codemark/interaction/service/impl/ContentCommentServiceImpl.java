package com.codemark.interaction.service.impl;

import com.codemark.interaction.entity.ContentComment;
import com.codemark.interaction.mapper.ContentCommentMapper;
import com.codemark.interaction.service.ContentCommentService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 评论表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class ContentCommentServiceImpl extends ServiceImpl<ContentCommentMapper, ContentComment> implements ContentCommentService {

}
