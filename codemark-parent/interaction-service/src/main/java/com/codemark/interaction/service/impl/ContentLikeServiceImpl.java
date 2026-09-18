package com.codemark.interaction.service.impl;

import com.codemark.interaction.entity.ContentLike;
import com.codemark.interaction.mapper.ContentLikeMapper;
import com.codemark.interaction.service.ContentLikeService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

/**
 * 点赞表 服务实现类
 *
 * @author codemark
 * @since 2026-09-10
 */
@Service
public class ContentLikeServiceImpl extends ServiceImpl<ContentLikeMapper, ContentLike> implements ContentLikeService {

}
